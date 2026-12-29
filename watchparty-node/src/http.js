'use strict';
// HTTP API：与 Go watchparty-server internal/api/server.go 逐路由兼容。
// 事件广播经 WsBus 走 WebSocket；若配置了 LiveKit 则同时发布到 LiveKit room。
const crypto = require('crypto');
const fs = require('fs');
const path = require('path');
const { newEnvelope, normalizePlayback, ProtocolVersion } = require('./model');
const { createSpiderHandlers } = require('./spider');
const { StoreError } = require('./store');

const MAX_BODY = 64 << 10;
const commandTypes = new Set(['PLAY', 'PAUSE', 'SEEK', 'SET_SPEED', 'LOAD', 'CHANGE_EPISODE']);

function randomCode(alphabet, length) {
  const bytes = crypto.randomBytes(length);
  let out = '';
  for (let i = 0; i < length; i++) out += alphabet[bytes[i] % alphabet.length];
  return out;
}
const runeCount = (s) => Array.from(String(s)).length;

function validRoomCode(code, alphabet, length) {
  if (code.length !== length) return false;
  for (const ch of code) if (!alphabet.includes(ch)) return false;
  return true;
}

function safeEqual(a, b) {
  const ba = Buffer.from(a), bb = Buffer.from(b);
  const len = Math.max(ba.length, bb.length, 1);
  const pa = Buffer.alloc(len), pb = Buffer.alloc(len);
  ba.copy(pa, 0); bb.copy(pb, 0);
  return crypto.timingSafeEqual(pa, pb);
}

// ---------------- 严格 JSON 解码（对齐 Go DisallowUnknownFields） ----------------
function decodeStrict(raw, shape) {
  let parsed;
  try { parsed = JSON.parse(raw || ''); } catch (e) { return { error: 'invalid_json: ' + e.message }; }
  if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) return { error: 'invalid_json: body must be an object' };
  const out = {};
  for (const key of Object.keys(parsed)) {
    if (!Object.prototype.hasOwnProperty.call(shape, key)) return { error: 'invalid_json: unknown field "' + key + '"' };
  }
  for (const key of Object.keys(shape)) {
    const validator = shape[key];
    const value = parsed[key];
    if (typeof validator === 'function') {
      const err = validator(value, parsed);
      if (err) return { error: err };
      if (value !== undefined) out[key] = value;
    } else {
      // 简单类型校验
      const type = validator;
      if (value === undefined) continue;
      const ok =
        (type === 'string' && typeof value === 'string') ||
        (type === 'number' && typeof value === 'number') ||
        (type === 'boolean' && typeof value === 'boolean') ||
        (type === 'object' && value !== null && typeof value === 'object' && !Array.isArray(value));
      if (!ok) return { error: 'invalid_json: field "' + key + '" must be ' + type };
      out[key] = value;
    }
  }
  return { value: out };
}

const mediaShape = {
  siteKey: 'string', vodId: 'string', vodName: 'string', vodPic: 'string',
  flag: 'string', episodeName: 'string', episodeIndex: 'number',
  url: 'string', title: 'string', currentIndex: 'number',
  httpHeaders: (v) => (v === undefined || v === null || typeof v === 'object' ? null : 'invalid_json: httpHeaders must be an object'),
  episodes: (v) => {
    if (v === undefined || v === null) return null;
    if (!Array.isArray(v)) return 'invalid_json: episodes must be an array';
    for (const e of v) if (!e || typeof e !== 'object' || typeof e.name !== 'string') return 'invalid_json: episodes items need name';
    return null;
  },
};
const playbackStateShape = {
  media: (v) => {
    if (v === undefined || v === null || typeof v !== 'object' || Array.isArray(v)) return 'invalid_json: media must be an object';
    return null;
  },
  positionMs: 'number', durationMs: 'number', playing: 'boolean', speed: 'number', updatedAt: 'number',
};

function validateMedia(media, allowUrlMode, maxSourceURLLength = 4096) {
  if (!media || typeof media !== 'object') return 'invalid_media: media is required';
  const hasVod = media.siteKey && media.vodId;
  const hasUrl = allowUrlMode && typeof media.url === 'string' && media.url !== '';
  if (!hasVod && !hasUrl) {
    return allowUrlMode ? 'invalid_media: siteKey and vodId, or url are required' : 'invalid_media: siteKey and vodId are required';
  }
  if (hasUrl) {
    if (media.url.length > maxSourceURLLength) return 'invalid_media: url is too long';
    if (!/^https?:\/\//.test(media.url)) return 'invalid_media: url must use HTTP or HTTPS';
  }
  return null;
}

function validateSourceURL(raw, maxLen) {
  if (raw.length > maxLen) return 'source URL is too long';
  let parsed;
  try { parsed = new URL(raw); } catch (e) { return 'source URL must be an absolute HTTP or HTTPS URL'; }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') return 'source URL must use HTTP or HTTPS';
  if (!parsed.hostname) return 'source URL must be an absolute HTTP or HTTPS URL';
  if (parsed.username || parsed.password) return 'source URL cannot contain user information or a fragment';
  if (parsed.hash) return 'source URL cannot contain user information or a fragment';
  const host = parsed.hostname.toLowerCase();
  if (host === 'localhost') return 'source URL cannot use localhost or a loopback address';
  return null;
}

function normalizeSourceBundle(bundle, maxLen) {
  if (bundle === undefined || bundle === null) return { value: null };
  return (() => {
    if (bundle.version !== 1) return { error: 'source bundle version is unsupported' };
    const n = { version: 1 };
    if (typeof bundle.vodConfigUrl === 'string') n.vodConfigUrl = bundle.vodConfigUrl.trim();
    else if ('vodConfigUrl' in bundle) return { error: 'invalid source bundle' };
    if (typeof bundle.liveConfigUrl === 'string') n.liveConfigUrl = bundle.liveConfigUrl.trim();
    else if ('liveConfigUrl' in bundle) return { error: 'invalid source bundle' };
    if ((!n.vodConfigUrl || n.vodConfigUrl === '') && (!n.liveConfigUrl || n.liveConfigUrl === '')) return { value: null };
    for (const u of [n.vodConfigUrl, n.liveConfigUrl]) {
      if (!u) continue;
      const err = validateSourceURL(u, maxLen);
      if (err) return { error: err };
    }
    return { value: n };
  })();
}

function createServerApp(ctx) {
  const { cfg, store, signer, bus, livekit } = ctx;
  const driverAccess = () => ctx.driver;
  const resolverAccess = () => ctx.resolver;
  const spider = createSpiderHandlers(ctx);
  const alphabet = cfg.roomCodeAlphabet;
  const codeLen = cfg.roomCodeLength;

  // ---------------- 基础工具 ----------------
  function writeJSON(res, status, value) {
    const body = JSON.stringify(value);
    res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end(body);
  }
  function writeError(res, status, code, message) {
    writeJSON(res, status, { error: { code, message } });
  }
  function readBody(req, res) {
    return new Promise((resolve) => {
      const chunks = [];
      let size = 0;
      req.on('data', (c) => {
        size += c.length;
        if (size > MAX_BODY) { req.destroy(); resolve(null); return; }
        chunks.push(c);
      });
      req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
      req.on('error', () => resolve(null));
    });
  }
  function withSession(handler) {
    return async (req, res, params) => {
      const auth = req.headers['authorization'] || '';
      const token = auth.replace(/^Bearer\s+/i, '').trim();
      let claims;
      try { claims = signer.verify(token); } catch (e) { claims = null; }
      const code = (params.code || '').toUpperCase();
      if (!claims || claims.room !== code) return writeError(res, 401, 'invalid_session', 'Session is invalid or expired');
      let p;
      try {
        p = store.participant(claims.room, claims.participant);
      } catch (e) { p = null; }
      if (!p || p.deviceId !== claims.device || !p.active) {
        return writeError(res, 401, 'inactive_session', 'Participant is no longer active');
      }
      return handler(req, res, params, claims);
    };
  }

  // ---------------- 实时发布 ----------------
  async function publish(room, envelope, reliable) {
    bus.publish(room.code, envelope);
    if (livekit && livekit.enabled) {
      try { await livekit.broadcast(room.livekitRoom, Buffer.from(JSON.stringify(envelope)), !!reliable); }
      catch (e) { console.error('[livekit] broadcast error:', e.message); }
    }
  }
  function broadcastRoomEvent(room, kind, sender, payload) {
    const envelope = newEnvelope(kind, room, sender, payload);
    publish(room, envelope, true).catch(() => {});
  }

  // ---------------- 处理器 ----------------
  function health(req, res) {
    writeJSON(res, 200, { status: 'ok', version: ProtocolVersion });
  }
  function serverTime(req, res) {
    writeJSON(res, 200, { serverTime: Date.now() });
  }

  async function createRoom(req, res) {
    const raw = await readBody(req, res);
    if (raw === null) return writeError(res, 400, 'invalid_json', 'Request body too large');
    const dec = decodeStrict(raw, {
      createKey: 'string', roomCode: 'string', nickname: 'string', deviceID: 'string',
      media: (v) => (v && typeof v === 'object' ? null : 'invalid_json: media must be an object'),
      playback: (v) => (v === undefined || v === null || (typeof v === 'object' && !Array.isArray(v)) ? null : 'invalid_json: playback must be an object'),
      sourceBundle: (v) => (v === undefined || v === null || (typeof v === 'object' && !Array.isArray(v)) ? null : 'invalid_json: sourceBundle must be an object'),
      peekproLocal: 'boolean',
    });
    if (dec.error) return writeError(res, 400, 'invalid_json', dec.error);
    const reqData = dec.value;
    if (!safeEqual(crypto.createHash('sha256').update(String(reqData.createKey || '')).digest(), crypto.createHash('sha256').update(cfg.createKey).digest())) {
      return writeError(res, 403, 'invalid_create_key', 'Create key is invalid');
    }
    const identErr = validateIdentity(reqData.nickname, reqData.deviceID);
    if (identErr) return writeError(res, 400, 'invalid_identity', identErr);
    const mediaErr = validateMedia(reqData.media, true, cfg.maxSourceURLLength);
    if (mediaErr) return writeError(res, 400, 'invalid_media', mediaErr);
    const sb = normalizeSourceBundle(reqData.sourceBundle, cfg.maxSourceURLLength);
    if (sb.error) return writeError(res, 400, 'invalid_source_bundle', sb.error);
    const customCode = String(reqData.roomCode || '').toUpperCase().trim();
    if (customCode !== '' && !validRoomCode(customCode, alphabet, codeLen)) {
      return writeError(res, 400, 'invalid_room_code', 'Room code must contain 6 allowed characters');
    }
    const now = Date.now();
    const attempts = customCode !== '' ? 1 : 10;
    for (let attempt = 0; attempt < attempts; attempt++) {
      const code = customCode !== '' ? customCode : randomCode(alphabet, codeLen);
      const id = 'p_' + randomCode(alphabet, 12);
      const roomName = 'wp_' + code.toLowerCase() + '_' + randomCode(alphabet, 6).toLowerCase();
      let state = normalizePlayback({ media: reqData.media, speed: 1 }, now);
      if (reqData.playback) state = normalizePlayback(Object.assign({}, reqData.playback, { media: reqData.media }), now);
      const idleSince = state.playing ? 0 : now;
      const room = {
        code, livekitRoom: roomName, hostId: id, controllerId: id, sequence: 1, mediaEpoch: 1,
        playback: state, sourceBundle: sb.value || null,
        createdAt: now, emptySince: 0, playbackIdleSince: idleSince, expiresAt: now + cfg.emptyRoomTTLMs, closed: false,
      };
      const participant = {
        id, roomCode: code, deviceId: reqData.deviceID, nickname: clean(reqData.nickname),
        joinedAt: now, lastSeenAt: now, active: true, micBlocked: false,
      };
      try {
        if (livekit && livekit.enabled) await livekit.createRoom(roomName, 50);
      } catch (e) { return writeError(res, 502, 'livekit_error', e.message); }
      try {
        store.createRoom(room, participant);
      } catch (e) {
        if (e && e.isConstraint) {
          if (customCode !== '') return writeError(res, 409, 'room_code_in_use', 'Room code is already in use');
          continue;
        }
        if (livekit && livekit.enabled) livekit.deleteRoom(roomName).catch(() => {});
        return writeError(res, 500, 'database_error', e.message);
      }
      const response = buildSession(room, participant);
      try {
        if (reqData.peekproLocal && driverAccess()) await driverAccess().activateForRoom(code, { nickname: '本机PeekPro' });
      } catch (e) { console.warn('[createRoom] peekpro driver join failed:', e.message); }
      return writeJSON(res, 201, response);
    }
    return writeError(res, 503, 'code_exhausted', 'Could not allocate a room code');
  }

  function buildSession(room, p) {
    const livekitToken = livekit && livekit.enabled ? livekit.token(room.livekitRoom, p.id, p.nickname, !p.micBlocked, 5 * 60 * 1000) : '';
    const sessionToken = signer.sign({
      room: room.code, participant: p.id, device: p.deviceId, exp: Math.floor((Date.now() + cfg.sessionTTLMs) / 1000),
    });
    let snapshot;
    try { snapshot = store.snapshot(room.code); } catch (e) { snapshot = null; }
    return { roomCode: room.code, participantId: p.id, sessionToken, livekitUrl: cfg.livekitUrl, livekitToken, snapshot };
  }

  async function joinRoom(req, res, params) {
    const code = (params.code || '').toUpperCase();
    if (!validRoomCode(code, alphabet, codeLen)) return writeError(res, 404, 'room_not_found', 'Room not found');
    const raw = await readBody(req, res);
    if (raw === null) return writeError(res, 400, 'invalid_json', 'Request body too large');
    const dec = decodeStrict(raw, { nickname: 'string', deviceID: 'string', peekproLocal: 'boolean' });
    if (dec.error) return writeError(res, 400, 'invalid_json', dec.error);
    const identErr = validateIdentity(dec.value.nickname, dec.value.deviceID);
    if (identErr) return writeError(res, 400, 'invalid_identity', identErr);
    let room;
    try { room = store.room(code); } catch (e) { return writeError(res, 404, 'room_not_found', 'Room not found'); }
    const now = Date.now();
    let p;
    try {
      p = store.upsertParticipant({
        id: 'p_' + randomCode(alphabet, 12), roomCode: code, deviceId: dec.value.deviceID,
        nickname: clean(dec.value.nickname), joinedAt: now, lastSeenAt: now, active: true, micBlocked: false,
      });
    } catch (e) {
      if (e instanceof StoreError && e.code === 'room_full') return writeError(res, 409, 'room_full', 'Room is full');
      return writeError(res, 500, 'database_error', e.message);
    }
    try { room = store.touchSequence(code); } catch (e) { return writeError(res, 500, 'database_error', e.message); }
    const response = buildSession(room, p);
    try {
      if (dec.value.peekproLocal && driverAccess()) await driverAccess().activateForRoom(code, { nickname: '本机PeekPro' });
    } catch (e) { console.warn('[joinRoom] peekpro driver join failed:', e.message); }
    broadcastRoomEvent(room, 'PARTICIPANTS', p.id, response.snapshot ? response.snapshot.participants : []);
    return writeJSON(res, 200, response);
  }

  function snapshot(req, res, params, claims) {
    try {
      const snap = store.snapshot(claims.room);
      return writeJSON(res, 200, snap);
    } catch (e) {
      return writeError(res, 404, 'room_not_found', 'Room not found');
    }
  }

  function refresh(req, res, params, claims) {
    let room, p;
    try { room = store.room(claims.room); p = store.participant(claims.room, claims.participant); }
    catch (e) { return writeError(res, 404, 'room_not_found', 'Room not found'); }
    return writeJSON(res, 200, buildSession(room, p));
  }

  function heartbeat(req, res, params, claims) {
    try { store.heartbeat(claims.room, claims.participant, Date.now()); } catch (e) { /* ignore */ }
    res.writeHead(204); res.end();
  }

  function leave(req, res, params, claims) {
    const now = Date.now();
    try { store.setParticipantActive(claims.room, claims.participant, false, now); } catch (e) { /* ignore */ }
    let room;
    try { room = store.room(claims.room); } catch (e) { res.writeHead(204); res.end(); return; }
    if (room.hostId === claims.participant || room.controllerId === claims.participant) reconcileAuthority(room);
    try { room = store.reconcileEmpty(claims.room, now, cfg.emptyRoomTTLMs); } catch (e) { /* ignore */ }
    try { room = store.touchSequence(claims.room); } catch (e) { /* ignore */ }
    let participants = [];
    try { participants = store.participants(claims.room, true); } catch (e) { /* ignore */ }
    broadcastRoomEvent(room, 'PARTICIPANTS', claims.participant, participants);
    res.writeHead(204); res.end();
  }

  function closeRoom(req, res, params, claims) {
    let room;
    try { room = store.room(claims.room); } catch (e) { return writeError(res, 404, 'room_not_found', 'Room not found'); }
    if (room.hostId !== claims.participant) return writeError(res, 403, 'host_required', 'Only the host can close the room');
    try { room = store.touchSequence(claims.room); } catch (e) { /* ignore */ }
    broadcastRoomEvent(room, 'ROOM_CLOSED', claims.participant, { reason: 'host_closed' });
    if (livekit && livekit.enabled) livekit.deleteRoom(room.livekitRoom).catch(() => {});
    try { store.deleteRoom(claims.room); } catch (e) { /* ignore */ }
    if (driverAccess() && driverAccess().activeRoom === claims.room) driverAccess().deactivate();
    res.writeHead(204); res.end();
  }

  async function handlePlayback(req, res, params, claims, reliable) {
    const raw = await readBody(req, res);
    if (raw === null) return writeError(res, 400, 'invalid_json', 'Request body too large');
    const dec = decodeStrict(raw, {
      type: 'string',
      state: (v) => (v && typeof v === 'object' && !Array.isArray(v) ? null : 'invalid_json: state must be an object'),
    });
    if (dec.error) return writeError(res, 400, 'invalid_json', dec.error);
    let type = String(dec.value.type || '');
    if (reliable && !commandTypes.has(type)) return writeError(res, 400, 'invalid_command', 'Unsupported playback command');
    if (!reliable) type = 'SNAPSHOT';
    const mediaChanged = type === 'LOAD' || type === 'CHANGE_EPISODE';
    const mediaErr = mediaChanged ? validateMedia(dec.value.state && dec.value.state.media, true, cfg.maxSourceURLLength) : null;
    if (mediaErr) return writeError(res, 400, 'invalid_media', mediaErr);
    const result = applyPlaybackInternal(claims.room, claims.participant, { type, state: dec.value.state || {} }, reliable);
    if (!result.ok) return writeError(res, result.status, result.code, result.message);
    return writeJSON(res, 200, result.envelope);
  }

  // 供 HTTP 处理器与 PeekPro 驱动共用的播放状态应用逻辑
  function applyPlaybackInternal(roomCode, participantId, req, reliable) {
    let state;
    try { state = normalizePlayback(req.state || {}); } catch (e) { return { ok: false, status: 400, code: 'invalid_state', message: e.message }; }
    let room;
    try {
      const r = store.applyPlayback(roomCode, participantId, state, req.type === 'LOAD' || req.type === 'CHANGE_EPISODE', reliable);
      room = r.room; state = r.state;
    } catch (e) {
      if (e instanceof StoreError) {
        if (e.code === 'controller_required') return { ok: false, status: 403, code: 'controller_required', message: 'Playback control permission is required' };
        if (e.code === 'controller_not_active') return { ok: false, status: 403, code: 'controller_not_active', message: 'Only the active controller can publish playback snapshots' };
        if (e.code === 'not_found') return { ok: false, status: 404, code: 'room_not_found', message: 'Room not found' };
      }
      return { ok: false, status: 500, code: 'database_error', message: e.message };
    }
    const envelope = newEnvelope(req.type, room, participantId, state);
    publish(room, envelope, reliable).catch((e) => console.error('[publish] error:', e.message));
    return { ok: true, envelope, room };
  }

  async function sources(req, res, params, claims) {
    let room;
    try { room = store.room(claims.room); } catch (e) { return writeError(res, 404, 'room_not_found', 'Room not found'); }
    if (room.hostId !== claims.participant) return writeError(res, 403, 'host_required', 'Only the host can update shared sources');
    const raw = await readBody(req, res);
    if (raw === null) return writeError(res, 400, 'invalid_json', 'Request body too large');
    const dec = decodeStrict(raw, { sourceBundle: (v) => (v === undefined || v === null || typeof v === 'object' ? null : 'invalid_json: sourceBundle must be an object') });
    if (dec.error) return writeError(res, 400, 'invalid_json', dec.error);
    const sb = normalizeSourceBundle(dec.value.sourceBundle, cfg.maxSourceURLLength);
    if (sb.error) return writeError(res, 400, 'invalid_source_bundle', sb.error);
    try { room = store.setSourceBundle(claims.room, sb.value); } catch (e) { return writeError(res, 500, 'database_error', e.message); }
    broadcastRoomEvent(room, 'SOURCE_BUNDLE', claims.participant, room.sourceBundle);
    return writeJSON(res, 200, room);
  }

  async function chat(req, res, params, claims) {
    const raw = await readBody(req, res);
    if (raw === null) return writeError(res, 400, 'invalid_json', 'Request body too large');
    const dec = decodeStrict(raw, { text: 'string' });
    if (dec.error) return writeError(res, 400, 'invalid_json', dec.error);
    const text = String(dec.value.text || '').trim();
    const n = runeCount(text);
    if (n < 1 || n > 500) return writeError(res, 400, 'invalid_message', 'Message must contain 1 to 500 characters');
    let p, room;
    try { p = store.participant(claims.room, claims.participant); } catch (e) { return writeError(res, 401, 'inactive_session', 'Participant is no longer active'); }
    try { room = store.touchSequence(claims.room); } catch (e) { return writeError(res, 500, 'database_error', e.message); }
    const m = {
      id: 'm_' + randomCode(alphabet, 16), roomCode: claims.room, participantId: p.id,
      nickname: p.nickname, text, createdAt: Date.now(),
    };
    try { store.addMessage(m); } catch (e) { return writeError(res, 500, 'database_error', e.message); }
    const envelope = newEnvelope('CHAT', room, p.id, m);
    publish(room, envelope, true).catch((e) => console.error('[publish] error:', e.message));
    return writeJSON(res, 201, m);
  }

  async function controller(req, res, params, claims) {
    let room;
    try { room = store.room(claims.room); } catch (e) { return writeError(res, 404, 'room_not_found', 'Room not found'); }
    if (room.hostId !== claims.participant) return writeError(res, 403, 'host_required', 'Only the host can transfer control');
    const raw = await readBody(req, res);
    if (raw === null) return writeError(res, 400, 'invalid_json', 'Request body too large');
    const dec = decodeStrict(raw, { participantId: 'string', action: 'string' });
    if (dec.error) return writeError(res, 400, 'invalid_json', dec.error);
    let target;
    try { target = store.participant(claims.room, dec.value.participantId); } catch (e) { target = null; }
    if (!target || !target.active) return writeError(res, 404, 'participant_not_found', 'Participant not found');
    try { room = store.setController(claims.room, target.id); } catch (e) { return writeError(res, 500, 'database_error', e.message); }
    broadcastRoomEvent(room, 'AUTHORITY', claims.participant, { hostId: room.hostId, controllerId: room.controllerId });
    return writeJSON(res, 200, room);
  }

  function requestControl(req, res, params, claims) {
    let p, room;
    try { p = store.participant(claims.room, claims.participant); } catch (e) { p = null; }
    try { room = store.touchSequence(claims.room); } catch (e) { /* ignore */ }
    if (p && room) broadcastRoomEvent(room, 'CONTROL_REQUEST', p.id, p);
    res.writeHead(204); res.end();
  }

  async function playbackControl(req, res, params, claims) {
    let room;
    try { room = store.room(claims.room); } catch (e) { return writeError(res, 404, 'room_not_found', 'Room not found'); }
    if (room.hostId !== claims.participant) return writeError(res, 403, 'host_required', 'Only the host can manage playback control');
    const targetId = params.participantId;
    let target;
    try { target = store.participant(claims.room, targetId); } catch (e) { target = null; }
    if (!target || !target.active) return writeError(res, 404, 'participant_not_found', 'Participant not found');
    const granted = req.method === 'PUT';
    try { room = store.setPlaybackControl(claims.room, target.id, granted); }
    catch (e) {
      if (e instanceof StoreError && e.code === 'host_control_required') return writeError(res, 400, 'host_control_required', 'The host always has playback control');
      return writeError(res, 500, 'database_error', e.message);
    }
    broadcastRoomEvent(room, 'AUTHORITY', claims.participant, { hostId: room.hostId, controllerId: room.controllerId });
    res.writeHead(204); res.end();
  }

  async function moderation(req, res, params, claims) {
    let room;
    try { room = store.room(claims.room); } catch (e) { return writeError(res, 404, 'room_not_found', 'Room not found'); }
    if (room.hostId !== claims.participant) return writeError(res, 403, 'host_required', 'Only the host can moderate');
    const raw = await readBody(req, res);
    if (raw === null) return writeError(res, 400, 'invalid_json', 'Request body too large');
    const dec = decodeStrict(raw, { participantId: 'string', action: 'string' });
    if (dec.error) return writeError(res, 400, 'invalid_json', dec.error);
    const action = dec.value.action;
    if (action === 'mute_all') {
      let participants = [];
      try { participants = store.participants(room.code, true); } catch (e) { /* ignore */ }
      for (const participant of participants) {
        if (participant.id === room.hostId) continue;
        try { store.setMicBlocked(room.code, participant.id, true); } catch (e) { /* ignore */ }
        if (livekit && livekit.enabled) livekit.setCanPublish(room.livekitRoom, participant.id, false).catch(() => {});
      }
      try { room = store.touchSequence(room.code); } catch (e) { /* ignore */ }
      try { participants = store.participants(room.code, true); } catch (e) { /* ignore */ }
      broadcastRoomEvent(room, 'PARTICIPANTS', claims.participant, participants);
      res.writeHead(204); res.end(); return;
    }
    const targetId = dec.value.participantId;
    if (targetId === room.hostId) return writeError(res, 400, 'invalid_target', 'The host cannot moderate itself');
    let p;
    try { p = store.participant(room.code, targetId); } catch (e) { p = null; }
    if (!p || !p.active) return writeError(res, 404, 'participant_not_found', 'Participant not found');
    let err = null;
    switch (action) {
      case 'block_mic':
        try { store.setMicBlocked(room.code, p.id, true); } catch (e) { err = e; }
        if (!err && livekit && livekit.enabled) livekit.setCanPublish(room.livekitRoom, p.id, false).catch(() => {});
        break;
      case 'allow_mic':
        if (livekit && livekit.enabled) {
          try { await livekit.setCanPublish(room.livekitRoom, p.id, true); } catch (e) { err = e; }
          if (!err) { try { store.setMicBlocked(room.code, p.id, false); } catch (e) { /* ignore */ } }
        } else { try { store.setMicBlocked(room.code, p.id, false); } catch (e) { /* ignore */ } }
        break;
      case 'kick':
        if (livekit && livekit.enabled) livekit.setCanPublish(room.livekitRoom, p.id, false).catch(() => {});
        try { store.setParticipantActive(room.code, p.id, false, Date.now()); } catch (e) { err = e; }
        if (livekit && livekit.enabled) livekit.kick(room.livekitRoom, p.id).catch(() => {});
        if (!err && room.controllerId === p.id) {
          try { room = store.setController(room.code, room.hostId); } catch (e) { /* ignore */ }
          broadcastRoomEvent(room, 'AUTHORITY', claims.participant, { hostId: room.hostId, controllerId: room.controllerId });
        }
        break;
      default:
        return writeError(res, 400, 'invalid_action', 'Unsupported moderation action');
    }
    if (err) return writeError(res, 502, 'livekit_error', err.message);
    try { room = store.touchSequence(room.code); } catch (e) { /* ignore */ }
    let participants = [];
    try { participants = store.participants(room.code, true); } catch (e) { /* ignore */ }
    broadcastRoomEvent(room, 'PARTICIPANTS', claims.participant, participants);
    res.writeHead(204); res.end();
  }

  // ---------------- 权威调节（对齐 Go reconcileAuthority） ----------------
  function reconcileAuthority(room) {
    let active = [];
    try { active = store.participants(room.code, true); } catch (e) { return; }
    if (active.length === 0) return;
    let hostActive = false, controllerActive = false;
    for (const p of active) {
      if (p.id === room.hostId) hostActive = true;
      if (p.id === room.controllerId) controllerActive = true;
    }
    if (hostActive && controllerActive) return;
    let hostID = room.hostId, controllerID = room.controllerId;
    if (hostActive) {
      controllerID = hostID;
    } else {
      let next = active[0];
      if (controllerActive) {
        for (const p of active) { if (p.id === room.controllerId) { next = p; break; } }
      } else {
        for (const p of active) { if (p.canControl) { next = p; break; } }
      }
      hostID = next.id; controllerID = next.id;
    }
    let updated;
    try { updated = store.setAuthority(room.code, hostID, controllerID); } catch (e) { return; }
    broadcastRoomEvent(updated, 'AUTHORITY', '', { hostId: hostID, controllerId: controllerID });
  }

  // ---------------- 清理循环 ----------------
  function cleanupTick(now = Date.now()) {
    try { store.markStale(now - cfg.disconnectTTLMs); } catch (e) { console.error('[cleanup] markStale:', e.message); return; }
    let rooms = [];
    try { rooms = store.activeRooms(); } catch (e) { return; }
    for (let room of rooms) {
      try { reconcileAuthority(room); } catch (e) { /* ignore */ }
      try { room = store.room(room.code); } catch (e) { continue; }
      try { room = store.reconcileEmpty(room.code, now, cfg.emptyRoomTTLMs); } catch (e) { /* ignore */ }
      if (room.emptySince > 0 && now >= room.expiresAt) {
        if (livekit && livekit.enabled) livekit.deleteRoom(room.livekitRoom).catch(() => {});
        try { store.deleteRoom(room.code); } catch (e) { /* ignore */ }
        if (driverAccess() && driverAccess().activeRoom === room.code) driverAccess().deactivate();
        continue;
      }
      const idleTTL = cfg.playbackIdleTTLMs;
      if (room.playbackIdleSince > 0 && now - room.playbackIdleSince >= idleTTL) {
        closePlaybackIdleRoom(room);
      }
    }
  }

  function closePlaybackIdleRoom(room) {
    let closed;
    try { closed = store.touchSequence(room.code); } catch (e) { return; }
    const envelope = newEnvelope('ROOM_CLOSED', closed, '', { reason: 'playback_idle' });
    publish(closed, envelope, true).catch((e) => console.error('[cleanup] publish:', e.message));
    if (livekit && livekit.enabled) livekit.deleteRoom(closed.livekitRoom).catch(() => {});
    try { store.deleteRoom(room.code); } catch (e) { /* ignore */ }
    if (driverAccess() && driverAccess().activeRoom === room.code) driverAccess().deactivate();
  }

  // ---------------- 路由 ----------------
  const routes = [
    ['GET', '/healthz', health],
    ['GET', '/v1/time', serverTime],
    ['POST', '/v1/rooms', createRoom],
    ['POST', '/v1/rooms/{code}/join', joinRoom],
    ['GET', '/v1/rooms/{code}', withSession(snapshot)],
    ['POST', '/v1/rooms/{code}/refresh', withSession(refresh)],
    ['POST', '/v1/rooms/{code}/heartbeat', withSession(heartbeat)],
    ['POST', '/v1/rooms/{code}/leave', withSession(leave)],
    ['DELETE', '/v1/rooms/{code}', withSession(closeRoom)],
    ['POST', '/v1/rooms/{code}/playback', withSession((req, res, params, claims) => handlePlayback(req, res, params, claims, true))],
    ['POST', '/v1/rooms/{code}/snapshot', withSession((req, res, params, claims) => handlePlayback(req, res, params, claims, false))],
    ['PUT', '/v1/rooms/{code}/sources', withSession(sources)],
    ['POST', '/v1/rooms/{code}/chat', withSession(chat)],
    ['POST', '/v1/rooms/{code}/controller', withSession(controller)],
    ['POST', '/v1/rooms/{code}/controller/request', withSession(requestControl)],
    ['PUT', '/v1/rooms/{code}/controllers/{participantId}', withSession(playbackControl)],
    ['DELETE', '/v1/rooms/{code}/controllers/{participantId}', withSession(playbackControl)],
    ['POST', '/v1/rooms/{code}/moderation', withSession(moderation)],
  ];

  function matchRoute(method, pathname) {
    const segs = pathname.split('/').filter(Boolean);
    for (const [m, pattern, handler] of routes) {
      if (m !== method) continue;
      const psegs = pattern.split('/').filter(Boolean);
      if (psegs.length !== segs.length) continue;
      const params = {};
      let ok = true;
      for (let i = 0; i < segs.length; i++) {
        if (psegs[i].startsWith('{') && psegs[i].endsWith('}')) params[psegs[i].slice(1, -1)] = decodeURIComponent(segs[i]);
        else if (psegs[i] !== segs[i]) { ok = false; break; }
      }
      if (ok) return { handler, params };
    }
    return null;
  }

  // 静态资源（Web UI）
  const webDir = path.join(__dirname, 'web');
  const staticFiles = {
    '/': ['index.html', 'text/html; charset=utf-8'],
    '/app.js': ['app.js', 'application/javascript; charset=utf-8'],
    '/style.css': ['style.css', 'text/css; charset=utf-8'],
  };

  async function handler(req, res) {
    const url = new URL(req.url, 'http://localhost');
    const pathname = url.pathname;
    res.setHeader('Cache-Control', 'no-store');
    res.setHeader('X-Content-Type-Options', 'nosniff');
    if (req.method === 'GET' && staticFiles[pathname]) {
      const [file, type] = staticFiles[pathname];
      try {
        const content = fs.readFileSync(path.join(webDir, file));
        res.writeHead(200, { 'Content-Type': type, 'Content-Length': content.length });
        res.end(content);
        return;
      } catch (e) {
        res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
        res.end('not found');
        return;
      }
    }
    // ---- CatVod/T4 蜘蛛站点表层（PeekPro 内部导入后按此协议查询本服务） ----
    const segs = pathname.split('/').filter(Boolean);
    if (segs[0] === 'spider') {
      await spider.dispatch(req, res, segs);
      return;
    }
    if ((req.method === 'GET' || req.method === 'POST') && (pathname === '/config' || pathname === '/full-config')) {
      const json = JSON.stringify(spider.config());
      res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(json) });
      res.end(json);
      return;
    }
    if (req.method === 'GET' && pathname === '/health') {
      const json = JSON.stringify(spider.health());
      res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(json) });
      res.end(json);
      return;
    }
    if (req.method === 'GET' && pathname === '/check') {
      const json = JSON.stringify(spider.check());
      res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(json) });
      res.end(json);
      return;
    }
    if (req.method === 'GET' && pathname === '/peekpro/resolve') {
      const roomCode = new URL(req.url, 'http://localhost').searchParams.get('room') || '';
      const json = JSON.stringify(spider.resolveStatus(roomCode.toUpperCase()));
      res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(json) });
      res.end(json);
      return;
    }
    const route = matchRoute(req.method, pathname);
    if (!route) {
      if (req.method === 'GET') return writeError(res, 404, 'not_found', 'Not found');
      res.writeHead(404, { 'Content-Type': 'application/json; charset=utf-8' });
      res.end(JSON.stringify({ error: { code: 'not_found', message: 'Not found' } }));
      return;
    }
    await route.handler(req, res, route.params);
  }

  function urlForRoom(code) {
    return 'picktv://party?server=' + encodeURIComponent(cfg.publicUrl) + '&room=' + encodeURIComponent(code);
  }

  return {
    handler,
    internal: {
      getStore: () => store,
      applyPlayback: applyPlaybackInternal,
      broadcastRoomEvent,
      buildSession,
      randomId: (prefix, len = 12) => prefix + '_' + randomCode(alphabet, len),
      claimsForToken: (token) => signer.verify(token),
      joinAsDevice(roomCode, opts) {
        const now = Date.now();
        const id = 'p_' + randomCode(alphabet, 12);
        const p = store.upsertParticipant({
          id, roomCode, deviceId: opts.deviceId, nickname: clean(opts.nickname || '本机PeekPro'),
          joinedAt: now, lastSeenAt: now, active: true, micBlocked: false,
        });
        let room = store.touchSequence(roomCode);
        const session = buildSession(room, p);
        broadcastRoomEvent(room, 'PARTICIPANTS', p.id, store.participants(roomCode, true));
        return { participant: p, session, claims: { room: room.code, participant: p.id, device: p.deviceId } };
      },
    },
    urlForRoom,
    cleanupTick,
    store,
  };
}

function validateIdentity(nickname, deviceID) {
  const n = runeCount(String(nickname || '').trim());
  if (n < 1 || n > 24) return 'nickname must contain 1 to 24 characters';
  const d = String(deviceID || '');
  if (d.length < 8 || d.length > 128) return 'deviceId must contain 8 to 128 characters';
  return null;
}
function clean(nickname) { return String(nickname || '').trim(); }

module.exports = { createServerApp, validateIdentity, decodeStrict, normalizeSourceBundle, validateMedia, randomCode, validRoomCode, safeEqual };
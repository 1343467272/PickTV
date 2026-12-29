'use strict';

const { EventEmitter } = require('events');
const { AppError, clone, fetchBuffer, sleep } = require('./util');
const { WsClient } = require('./ws-client');

const ROOM_ALPHABET = 'ABCDEFGHJKLMNPQRSTUVWXYZ0123456789';
const PLAYBACK_TYPES = new Set(['PLAY', 'PAUSE', 'SEEK', 'SET_SPEED', 'LOAD', 'CHANGE_EPISODE', 'SNAPSHOT']);
const MEASURE_DEBOUNCE = 120;

function normalizeRoomCode(code) {
  return String(code == null ? '' : code).trim().toUpperCase();
}

function isValidRoomCode(code) {
  const value = normalizeRoomCode(code);
  if (value.length !== 6) return false;
  for (const ch of value) if (!ROOM_ALPHABET.includes(ch)) return false;
  return true;
}

function normalizePlayback(raw) {
  const p = raw && typeof raw === 'object' ? raw : {};
  const num = (v) => (Number.isFinite(Number(v)) ? Number(v) : 0);
  return {
    media: p.media && typeof p.media === 'object' ? p.media : {},
    positionMs: Math.max(0, num(p.positionMs)),
    durationMs: Math.max(0, num(p.durationMs)),
    playing: !!p.playing,
    idle: !!p.idle,
    speed: Number(p.speed) >= 0.25 && Number(p.speed) <= 4 ? Number(p.speed) : 1,
    updatedAt: num(p.updatedAt) || Date.now(),
  };
}

function normalizeRoom(raw) {
  if (!raw || typeof raw !== 'object') return null;
  return {
    code: String(raw.code || ''),
    hostId: String(raw.hostId || ''),
    controllerId: String(raw.controllerId || ''),
    sequence: Number(raw.sequence) || 0,
    mediaEpoch: Number(raw.mediaEpoch) || 0,
    playback: raw.playback ? normalizePlayback(raw.playback) : null,
    sourceBundle: raw.sourceBundle || null,
    closed: !!raw.closed,
  };
}

function hasPlayableMedia(media) {
  if (!media || typeof media !== 'object') return false;
  if (media.siteKey && media.vodId) return true;
  return typeof media.url === 'string' && /^https?:\/\//i.test(media.url);
}

/** Mirrors Android MediaDescriptor.sameEpisode semantics. */
function sameEpisode(local, remote) {
  if (!local || !remote) return false;
  if (typeof remote.url === 'string' && remote.url && !(remote.siteKey && remote.vodId)) {
    return String(local.url || '') === String(remote.url);
  }
  if (typeof remote.url === 'string' && remote.url && !(local.siteKey && local.siteKey !== '__direct__')) {
    // URL mode with an extra site descriptor (rare) — prefer URL comparison
    if (String(local.url || '') === String(remote.url)) return true;
  }
  const val = (v) => String(v == null ? '' : v);
  if (val(local.siteKey) !== val(remote.siteKey)) return false;
  if (val(local.vodId) !== val(remote.vodId)) return false;
  if (val(local.flag) !== val(remote.flag)) return false;
  const remoteName = val(remote.episodeName);
  const localName = val(local.episodeName);
  if (remoteName && localName && remoteName === localName) return true;
  if (remote.episodeIndex !== undefined && remote.episodeIndex !== null && local.episodeIndex !== undefined && local.episodeIndex !== null) {
    return Number(remote.episodeIndex) === Number(local.episodeIndex);
  }
  return remoteName === '' && localName === '';
}

class PartyClient extends EventEmitter {
  constructor({ settingsStore, adapter }) {
    super();
    this.settings = settingsStore;
    this.adapter = adapter;
    this.session = null;
    this.room = null;
    this.participants = [];
    this.messages = [];
    this.ws = null;
    this.wsConnected = false;
    this.lastPlaybackSeq = 0;
    this.serverOffsetMs = 0;
    this.follow = false;
    this._forceSync = false;
    this._reconciling = false;
    this._mediaLoading = false;
    this._correcting = false;
    this._pendingServerUrl = '';
    this._timers = {};
    this._wsRetry = null;
    this._changeTimer = null;
    this._closedReason = '';
  }

  isJoined() {
    return !!(this.session && this.room);
  }

  myId() {
    return this.session ? this.session.participantId : '';
  }

  isHost() {
    return this.isJoined() && this.room.hostId === this.myId();
  }

  canControl() {
    if (!this.isJoined()) return false;
    const me = this.myId();
    if (this.room.hostId === me) return true;
    if (this.room.controllerId === me) return true;
    const p = this.participants.find((item) => item.id === me);
    return !!(p && p.canControl);
  }

  isActiveController() {
    return this.isJoined() && this.room.controllerId === this.myId();
  }

  getState() {
    const me = this.myId();
    return {
      joined: this.isJoined(),
      serverUrl: this.session ? this.session.serverUrl : (this.settings.get().party.serverUrl || ''),
      roomCode: this.session ? this.session.code : '',
      participantId: me,
      livekitUrl: this.session ? this.session.livekitUrl || '' : '',
      hasLivekitToken: !!(this.session && this.session.livekitToken),
      isHost: this.isHost(),
      isController: this.isActiveController(),
      canControl: this.canControl(),
      hostId: this.room ? this.room.hostId : '',
      controllerId: this.room ? this.room.controllerId : '',
      sequence: this.room ? this.room.sequence : 0,
      playback: this.room && this.room.playback ? clone(this.room.playback) : null,
      sourceBundle: this.room ? this.room.sourceBundle : null,
      participants: clone(this.participants),
      messages: clone(this.messages),
      wsConnected: this.wsConnected,
      following: this.isJoined() && !this.isActiveController(),
      closedReason: this._closedReason,
    };
  }

  _emitChange(immediate = false) {
    if (immediate) {
      if (this._changeTimer) {
        clearTimeout(this._changeTimer);
        this._changeTimer = null;
      }
      this.emit('change', this.getState());
      return;
    }
    if (this._changeTimer) return;
    this._changeTimer = setTimeout(() => {
      this._changeTimer = null;
      this.emit('change', this.getState());
    }, 80);
    if (this._changeTimer.unref) this._changeTimer.unref();
  }

  _notice(level, message) {
    this.emit('notice', { level, message });
  }

  _errorText(error) {
    if (!error) return '未知错误';
    const code = error.code || '';
    const map = {
      invalid_create_key: '建房口令（createKey）不正确，请在设置中填写',
      room_not_found: '房间不存在或已关闭',
      room_full: '房间人数已满',
      invalid_room_code: '房间码应为 6 位（字母 A-Z 数字 0-9，不含 I/O）',
      invalid_identity: '昵称需为 1-24 个字符，设备 ID 无效',
      invalid_media: '共享的媒体信息无效',
      invalid_source_bundle: '片源地址无法共享（需为公网或局域网 http/https 地址，不能是本机回环地址）',
      controller_required: '你没有播放控制权',
      controller_not_active: '当前同步设备已变更',
      host_required: '只有房主可以执行该操作',
      invalid_session: '会话已失效，请重新加入房间',
      inactive_session: '你已离开房间',
      invalid_message: '消息长度需为 1-500 个字符',
      livekit_error: '房间语音服务异常（不影响文字与播放同步）',
      invalid_json: '请求参数格式无效',
    };
    return map[code] || error.message || String(error);
  }

  async _request(method, fullUrl, { body, token, timeout = 10000, maxBytes = 2 * 1024 * 1024 } = {}) {
    const headers = {};
    if (body !== undefined && body !== null) headers['Content-Type'] = 'application/json';
    if (token) headers.Authorization = 'Bearer ' + token;
    let result;
    try {
      result = await fetchBuffer(fullUrl, {
        method,
        headers,
        body: body === undefined || body === null ? undefined : JSON.stringify(body),
        timeout,
        maxBytes,
      });
    } catch (error) {
      const err = new Error(error.message || '一起看服务端连接失败');
      err.status = 0;
      throw err;
    }
    if (result.status === 204) return { status: 204, data: null };
    let data = null;
    if (result.text) {
      try { data = JSON.parse(result.text); } catch (e) { data = null; }
    }
    if (!result.ok) {
      const info = data && data.error && typeof data.error === 'object' ? data.error : {};
      const err = new Error(info.message || (data && data.message) || `HTTP ${result.status}`);
      err.status = result.status;
      err.code = info.code || '';
      throw err;
    }
    return { status: result.status, data };
  }

  _serverBase(serverUrl) {
    const value = String(serverUrl || '').trim().replace(/\/+$/, '');
    if (!/^https?:\/\//i.test(value)) throw new AppError('一起看服务端地址需以 http:// 或 https:// 开头');
    return value;
  }

  async _api(method, path, body) {
    if (!this.session) throw new AppError('尚未加入一起看房间', 409);
    const url = this.session.serverUrl + path;
    try {
      return await this._request(method, url, { body, token: this.session.token });
    } catch (error) {
      if (error.status === 401 && !this._retriedRefresh) {
        await this._refreshToken().catch(() => {});
        this._retriedRefresh = true;
        try {
          return await this._request(method, url, { body, token: this.session.token });
        } finally {
          this._retriedRefresh = false;
        }
      }
      throw error;
    }
  }

  _wrapError(error) {
    if (error instanceof AppError) return error;
    return new AppError(this._errorText(error), error.status && error.status >= 400 && error.status < 600 ? error.status : 502);
  }

  _cleanup() {
    for (const timer of Object.values(this._timers)) {
      if (timer) clearInterval(timer);
    }
    this._timers = {};
    if (this._wsRetry) {
      clearTimeout(this._wsRetry);
      this._wsRetry = null;
    }
    if (this.ws) {
      const ws = this.ws;
      this.ws = null;
      try { ws.close(); } catch (e) { /* ignore */ }
    }
    this.wsConnected = false;
    this.session = null;
    this.room = null;
    this.participants = [];
    this.messages = [];
    this.lastPlaybackSeq = 0;
    this.follow = false;
    this._forceSync = false;
    this._reconciling = false;
    this._mediaLoading = false;
    this._correcting = false;
  }

  _applySessionSnapshot(data) {
    this.session = {
      serverUrl: this._pendingServerUrl,
      code: data.roomCode,
      token: data.sessionToken,
      participantId: data.participantId,
      livekitUrl: data.livekitUrl || '',
      livekitToken: data.livekitToken || '',
    };
    const snapshot = data.snapshot || {};
    if (snapshot.room) {
      this.room = normalizeRoom(snapshot.room);
      this.lastPlaybackSeq = this.room.sequence;
    } else {
      this.room = { code: data.roomCode, hostId: data.participantId, controllerId: data.participantId, sequence: 0, mediaEpoch: 1, playback: null, sourceBundle: null, closed: false };
      this.lastPlaybackSeq = 0;
    }
    this.participants = Array.isArray(snapshot.participants) ? snapshot.participants : [];
    this.messages = Array.isArray(snapshot.messages) ? snapshot.messages : [];
  }

  _startTimers() {
    this._stopTimers();
    const unref = (timer) => { if (timer && timer.unref) timer.unref(); return timer; };
    this._timers.heartbeat = unref(setInterval(() => this._heartbeat().catch(() => {}), 10000));
    this._timers.poll = unref(setInterval(() => this._poll().catch(() => {}), 2000));
    this._timers.snapshot = unref(setInterval(() => this._sendSnapshot().catch(() => {}), 1500));
    this._timers.sync = unref(setInterval(() => this._syncTick().catch(() => {}), 400));
    this._timers.refresh = unref(setInterval(() => this._refreshToken().catch(() => {}), 25 * 60 * 1000));
  }

  _stopTimers() {
    for (const timer of Object.values(this._timers)) {
      if (timer) clearInterval(timer);
    }
    this._timers = {};
  }

  async _calibrateClock() {
    try {
      const base = this.session.serverUrl;
      const t0 = Date.now();
      const res = await this._request('GET', base + '/v1/time', { timeout: 5000 });
      const t1 = Date.now();
      if (res.data && Number.isFinite(res.data.serverTime)) {
        this.serverOffsetMs = res.data.serverTime - Math.round((t0 + t1) / 2);
      }
    } catch (e) { /* ignore */ }
  }

  async create({ serverUrl, createKey, nickname, roomCode, media, playback, shareSources, sourceBundle } = {}) {
    const settings = this.settings.get();
    const server = this._serverBase(serverUrl || settings.party.serverUrl);
    const name = String(nickname || settings.party.nickname || '').trim();
    if (!name) throw new AppError('请填写昵称');
    if (Array.from(name).length > 24) throw new AppError('昵称最多 24 个字符');
    if (!media || typeof media !== 'object') throw new AppError('缺少要共享的媒体信息');
    const hasVod = !!(media.siteKey && media.vodId);
    const hasUrl = typeof media.url === 'string' && /^https?:\/\//i.test(media.url);
    if (!hasVod && !hasUrl) throw new AppError('请先选择要一起看的影片');
    if (hasUrl && !hasVod && media.url.length > 4096) throw new AppError('视频地址过长，无法共享');
    const body = {
      createKey: String(createKey === undefined ? (settings.party.createKey || '') : createKey),
      nickname: name,
      deviceID: settings.party.deviceId,
      media,
    };
    const code = normalizeRoomCode(roomCode || '');
    if (code) {
      if (!isValidRoomCode(code)) throw new AppError('房间码需为 6 位字母数字（不使用 I、O）');
      body.roomCode = code;
    }
    if (playback && typeof playback === 'object') {
      body.playback = {
        positionMs: Math.max(0, Number(playback.positionMs) || 0),
        durationMs: Math.max(0, Number(playback.durationMs) || 0),
        playing: !!playback.playing,
        idle: !!playback.idle,
        speed: Number(playback.speed) || 1,
      };
    }
    const shouldShare = shareSources === undefined ? settings.party.shareSources !== false : !!shareSources;
    const bundle = sourceBundle || (shouldShare ? this._buildSourceBundle() : null);
    if (bundle) body.sourceBundle = bundle;
    try {
      const res = await this._request('POST', server + '/v1/rooms', { body, timeout: 15000 });
      if (this.isJoined()) await this.leave({ notify: true });
      this._pendingServerUrl = server;
      this._closedReason = '';
      this._applySessionSnapshot(res.data);
      this.follow = false;
      this._forceSync = false;
      this._startTimers();
      this._connectWs();
      this._calibrateClock();
      this._emitChange(true);
      this.emit('joined', this.getState());
      return this.getState();
    } catch (error) {
      throw this._wrapError(error);
    }
  }

  _buildSourceBundle() {
    try {
      const active = this.adapter.getActiveSource ? this.adapter.getActiveSource() : null;
      if (!active || !active.url) return null;
      const parsed = new URL(active.url);
      if (!/^https?:$/.test(parsed.protocol)) return null;
      if (parsed.hostname === 'localhost' || parsed.hostname === '127.0.0.1' || parsed.hostname === '::1') return null;
      return { version: 1, vodConfigUrl: active.url };
    } catch (e) {
      return null;
    }
  }

  async join({ serverUrl, roomCode, nickname } = {}) {
    const settings = this.settings.get();
    const server = this._serverBase(serverUrl || settings.party.serverUrl);
    const code = normalizeRoomCode(roomCode);
    if (!isValidRoomCode(code)) throw new AppError('房间码应为 6 位（字母 A-Z 数字 0-9，不含 I/O）');
    const name = String(nickname || settings.party.nickname || '').trim();
    if (!name) throw new AppError('请填写昵称');
    if (Array.from(name).length > 24) throw new AppError('昵称最多 24 个字符');
    try {
      const res = await this._request('POST', `${server}/v1/rooms/${code}/join`, {
        body: { nickname: name, deviceID: settings.party.deviceId },
        timeout: 12000,
      });
      if (this.isJoined()) await this.leave({ notify: true });
      this._pendingServerUrl = server;
      this._closedReason = '';
      this._applySessionSnapshot(res.data);
      this.follow = true;
      this._forceSync = true;
      this._startTimers();
      this._connectWs();
      this._calibrateClock();
      this._emitChange(true);
      this.emit('joined', this.getState());
      this._scheduleSyncSoon();
      return this.getState();
    } catch (error) {
      throw this._wrapError(error);
    }
  }

  async leave({ notify = true } = {}) {
    const session = this.session;
    if (session && notify) {
      try {
        await this._request('POST', `${session.serverUrl}/v1/rooms/${session.code}/leave`, { body: {}, token: session.token, timeout: 5000 });
      } catch (e) { /* ignore */ }
    }
    this._cleanup();
    this._emitChange(true);
  }

  async closeRoom() {
    if (!this.isJoined()) throw new AppError('尚未加入房间', 409);
    if (!this.isHost()) throw new AppError('只有房主可以关闭房间', 403);
    const session = this.session;
    try {
      await this._request('DELETE', `${session.serverUrl}/v1/rooms/${session.code}`, { token: session.token, timeout: 8000 });
    } catch (error) {
      throw this._wrapError(error);
    }
    this._cleanup();
    this._emitChange(true);
  }

  async chat(text) {
    if (!this.isJoined()) throw new AppError('尚未加入房间', 409);
    const value = String(text == null ? '' : text).trim();
    if (!value) throw new AppError('消息不能为空');
    if (Array.from(value).length > 500) throw new AppError('消息最多 500 个字符');
    try {
      const res = await this._api('POST', `/v1/rooms/${this.session.code}/chat`, { text: value });
      if (res.data && res.data.id) this._appendMessage(res.data);
      return res.data;
    } catch (error) {
      throw this._wrapError(error);
    }
  }

  _appendMessage(message) {
    if (!message || !message.id) return;
    if (this.messages.some((item) => item.id === message.id)) return;
    this.messages.push(message);
    if (this.messages.length > 100) this.messages.splice(0, this.messages.length - 100);
    this._emitChange(true);
  }

  async requestControl() {
    if (!this.isJoined()) throw new AppError('尚未加入房间', 409);
    try {
      await this._api('POST', `/v1/rooms/${this.session.code}/controller/request`, {});
      this.emit('notice', { level: 'success', message: '已向房主发起控制权请求' });
    } catch (error) {
      throw this._wrapError(error);
    }
  }

  async transferControl(participantId) {
    if (!this.isHost()) throw new AppError('只有房主可以指定同步设备', 403);
    try {
      const res = await this._api('POST', `/v1/rooms/${this.session.code}/controller`, { participantId });
      if (res.data && res.data.hostId) {
        this.room = normalizeRoom(res.data);
        this.lastPlaybackSeq = Math.max(this.lastPlaybackSeq, this.room.sequence);
      }
      await this._poll().catch(() => {});
      this._emitChange(true);
    } catch (error) {
      throw this._wrapError(error);
    }
  }

  async setControl(participantId, granted) {
    if (!this.isHost()) throw new AppError('只有房主可以管理播放控制权', 403);
    try {
      await this._api(granted ? 'PUT' : 'DELETE', `/v1/rooms/${this.session.code}/controllers/${encodeURIComponent(participantId)}`);
      await this._poll().catch(() => {});
      this._emitChange(true);
    } catch (error) {
      throw this._wrapError(error);
    }
  }

  async kick(participantId) {
    if (!this.isHost()) throw new AppError('只有房主可以踢出成员', 403);
    try {
      await this._api('POST', `/v1/rooms/${this.session.code}/moderation`, { participantId, action: 'kick' });
      await this._poll().catch(() => {});
      this._emitChange(true);
    } catch (error) {
      throw this._wrapError(error);
    }
  }

  async _heartbeat() {
    if (!this.session) return;
    await this._request('POST', `${this.session.serverUrl}/v1/rooms/${this.session.code}/heartbeat`, {
      body: {}, token: this.session.token, timeout: 5000,
    });
  }

  async _refreshToken() {
    const session = this.session;
    if (!session) return;
    try {
      const res = await this._request('POST', `${session.serverUrl}/v1/rooms/${session.code}/refresh`, {
        body: {}, token: session.token, timeout: 8000,
      });
      if (this.session === session && res.data && res.data.sessionToken) {
        session.token = res.data.sessionToken;
        session.participantId = res.data.participantId || session.participantId;
        session.livekitUrl = res.data.livekitUrl || session.livekitUrl;
        session.livekitToken = res.data.livekitToken || session.livekitToken;
      }
    } catch (error) {
      if (error.status === 401 || error.status === 404) {
        await this._handleClosed('会话已过期，已离开房间');
      }
    }
  }

  async _poll() {
    const session = this.session;
    if (!session) return;
    let res;
    try {
      res = await this._request('GET', `${session.serverUrl}/v1/rooms/${session.code}`, { token: session.token, timeout: 8000 });
    } catch (error) {
      if (error.status === 401) {
        await this._refreshToken().catch(() => {});
      } else if (error.status === 404) {
        await this._handleClosed('房间已关闭');
      }
      return;
    }
    if (this.session !== session || !res.data) return;
    this._applySnapshot(res.data, { initial: false });
  }

  _applySnapshot(snapshot, { initial = false } = {}) {
    if (!snapshot || typeof snapshot !== 'object') return;
    const room = snapshot.room ? normalizeRoom(snapshot.room) : null;
    if (Array.isArray(snapshot.messages)) {
      const merged = [];
      const seen = new Set();
      for (const message of snapshot.messages) {
        if (!message || !message.id || seen.has(message.id)) continue;
        seen.add(message.id);
        merged.push(message);
      }
      if (!initial) {
        for (const message of this.messages) {
          if (message && message.id && !seen.has(message.id)) {
            seen.add(message.id);
            merged.push(message);
          }
        }
        merged.sort((a, b) => (a.createdAt || 0) - (b.createdAt || 0));
      }
      this.messages = merged.slice(-100);
    }
    if (Array.isArray(snapshot.participants)) {
      this.participants = snapshot.participants;
    }
    if (room) {
      const previousController = this.room ? this.room.controllerId : '';
      if (initial || room.sequence >= this.lastPlaybackSeq) {
        const playbackChanged = !this.room || !this.room.playback || room.sequence > this.lastPlaybackSeq
          || JSON.stringify(this.room.playback) !== JSON.stringify(room.playback);
        this.room = room;
        this.lastPlaybackSeq = Math.max(this.lastPlaybackSeq, room.sequence);
        if (playbackChanged) {
          const me = this.myId();
          if (room.controllerId === me) {
            this.follow = false;
          } else if (previousController !== room.controllerId || initial) {
            this.follow = true;
            this._forceSync = true;
          }
          this._scheduleSyncSoon();
        }
      } else {
        // Still refresh authority/participants without touching newer playback
        this.room = Object.assign({}, this.room, {
          hostId: room.hostId, controllerId: room.controllerId, sourceBundle: room.sourceBundle,
        });
        this.participants = Array.isArray(snapshot.participants) ? snapshot.participants : this.participants;
      }
    }
    this._emitChange(true);
  }

  _scheduleSyncSoon() {
    const timer = setTimeout(() => {
      this._syncTick().catch(() => {});
    }, 30);
    if (timer.unref) timer.unref();
  }

  async _onEnvelope(env) {
    if (!env || typeof env !== 'object') return;
    if (env.version !== 1) return;
    if (!this.session || env.roomId !== this.session.code) return;
    const type = String(env.type || '');
    if (PLAYBACK_TYPES.has(type)) {
      const sequence = Number(env.sequence) || 0;
      if (sequence < this.lastPlaybackSeq) return;
      const previousController = this.room ? this.room.controllerId : '';
      const playback = normalizePlayback(env.payload);
      const me = this.myId();
      const fromSelf = env.senderId === me;
      this.room = Object.assign({}, this.room, {
        sequence,
        mediaEpoch: env.mediaEpoch !== undefined ? Number(env.mediaEpoch) : this.room.mediaEpoch,
        playback,
      });
      if (type !== 'SNAPSHOT') this.room.controllerId = env.senderId || this.room.controllerId;
      this.lastPlaybackSeq = sequence;
      if (this.room.controllerId === me) {
        this.follow = false;
      } else if (!fromSelf) {
        this.follow = true;
        if (type === 'LOAD' || type === 'CHANGE_EPISODE' || this.room.controllerId !== previousController) {
          this._forceSync = true;
        }
      }
      this._emitChange(true);
      this._scheduleSyncSoon();
      return;
    }
    switch (type) {
      case 'CHAT':
        this._appendMessage(env.payload);
        break;
      case 'PARTICIPANTS':
        if (Array.isArray(env.payload)) {
          this.participants = env.payload;
          this._emitChange(true);
        }
        break;
      case 'AUTHORITY': {
        const payload = env.payload || {};
        const previousController = this.room ? this.room.controllerId : '';
        if (this.room) {
          if (payload.hostId) this.room.hostId = String(payload.hostId);
          if (payload.controllerId) this.room.controllerId = String(payload.controllerId);
          if (payload.sequence) {
            this.room.sequence = Math.max(this.room.sequence, Number(payload.sequence) || 0);
          }
        }
        const me = this.myId();
        if (this.room && this.room.controllerId === me) {
          this.follow = false;
          this._correcting = false;
        } else {
          this.follow = true;
          if (this.room && this.room.controllerId !== previousController) this._forceSync = true;
          this._scheduleSyncSoon();
        }
        this._emitChange(true);
        // Refresh everyone's canControl flags after authority changes.
        const timer = setTimeout(() => this._poll().catch(() => {}), 250);
        if (timer.unref) timer.unref();
        break;
      }
      case 'SOURCE_BUNDLE':
        if (this.room) this.room.sourceBundle = env.payload || null;
        this._emitChange(true);
        break;
      case 'CONTROL_REQUEST': {
        const who = env.payload || {};
        this._notice('info', `${who.nickname || '成员'} 请求播放控制权`);
        break;
      }
      case 'ROOM_CLOSED': {
        const reason = env.payload && env.payload.reason;
        const message = reason === 'playback_idle' ? '房间因长时间暂停播放已自动关闭' : '房间已被房主关闭';
        this._handleClosed(message);
        break;
      }
      default:
        break;
    }
  }

  async _handleClosed(message) {
    if (!this.session) return;
    this._closedReason = message || '';
    this._cleanup();
    this._emitChange(true);
    if (message) this._notice('warning', message);
  }

  _connectWs() {
    if (!this.session) return;
    const session = this.session;
    const wsUrl = session.serverUrl.replace(/^http/i, 'ws') + '/ws';
    const ws = new WsClient(wsUrl);
    this.ws = ws;
    ws.on('open', () => {
      if (this.ws !== ws || !this.session) return;
      ws.send(JSON.stringify({ type: 'hello', sessionToken: session.token }));
    });
    ws.on('message', (text) => {
      if (this.ws !== ws) return;
      let msg;
      try { msg = JSON.parse(text); } catch (e) { return; }
      if (!msg || typeof msg !== 'object') return;
      if (msg.type === 'hello-ok') {
        this.wsConnected = true;
        this._emitChange(true);
        this._poll().catch(() => {});
        return;
      }
      if (msg.type === 'pong') return;
      this._onEnvelope(msg).catch(() => {});
    });
    ws.on('close', () => {
      if (this.ws !== ws) return;
      this.ws = null;
      this.wsConnected = false;
      this._emitChange(true);
      if (!this.session) return;
      if (this._wsRetry) clearTimeout(this._wsRetry);
      this._wsRetry = setTimeout(() => {
        this._wsRetry = null;
        if (this.session) this._connectWs();
      }, 1200);
      if (this._wsRetry.unref) this._wsRetry.unref();
    });
    ws.connect().catch(() => { /* close handler schedules reconnect */ });
  }

  // ---------------- local playback notifications ----------------

  _localState(overrides) {
    const local = this.adapter.getLocalPlayback();
    if (!local) return null;
    const media = local.media || {};
    return Object.assign({
      media,
      positionMs: Math.max(0, Math.round(local.positionMs || 0)),
      durationMs: Math.max(0, Math.round(local.durationMs || 0)),
      playing: !!local.playing,
      idle: false,
      speed: Number(local.speed) || 1,
    }, overrides || {});
  }

  async _sendCommand(type, overrides) {
    if (!this.isJoined() || !this.canControl()) return null;
    const state = this._localState(overrides);
    if (!state) return null;
    try {
      const res = await this._api('POST', `/v1/rooms/${this.session.code}/playback`, { type, state });
      if (res.data) await this._onEnvelope(res.data);
      return res.data;
    } catch (error) {
      this._notice('error', '同步播放状态失败：' + this._errorText(error));
      return null;
    }
  }

  _mediaForCommand() {
    const local = this.adapter.getLocalPlayback();
    return local && local.media ? local.media : null;
  }

  /** Called by App after a local media load succeeds (user-initiated). */
  async onLocalLoad(media) {
    if (!this.isJoined() || !this.canControl()) return null;
    const previous = this.room && this.room.playback ? this.room.playback.media : null;
    const val = (v) => String(v == null ? '' : v);
    let type = 'LOAD';
    if (previous) {
      if (media && typeof media.url === 'string' && media.url && !(media.siteKey && media.vodId)) {
        type = 'LOAD';
      } else if (val(previous.siteKey) === val(media.siteKey) && val(previous.vodId) === val(media.vodId)) {
        type = 'CHANGE_EPISODE';
      }
    }
    return this._sendCommand(type, { media, positionMs: 0, durationMs: 0, playing: true, idle: false, speed: 1 });
  }

  async onLocalPause() {
    if (!this.isJoined() || !this.canControl()) return null;
    return this._sendCommand('PAUSE', { playing: false, idle: false });
  }

  async onLocalResume() {
    if (!this.isJoined() || !this.canControl()) return null;
    return this._sendCommand('PLAY', { playing: true, idle: false });
  }

  async onLocalSeek() {
    if (!this.isJoined() || !this.canControl()) return null;
    return this._sendCommand('SEEK', { idle: false });
  }

  async onLocalSpeed() {
    if (!this.isJoined() || !this.canControl()) return null;
    return this._sendCommand('SET_SPEED', { idle: false });
  }

  async onLocalIdle() {
    if (!this.isJoined() || !this.canControl()) return null;
    if (this.isHost()) {
      return this._sendCommand('PAUSE', { playing: false, idle: true, positionMs: 0 });
    }
    return this._sendCommand('PAUSE', { playing: false, idle: false });
  }

  async _sendSnapshot() {
    if (!this.isJoined() || !this.canControl() || !this.isActiveController()) return;
    if (this._reconciling || this._mediaLoading) return;
    const state = this._localState();
    if (!state) return;
    const local = this.adapter.getLocalPlayback();
    if (!local || !local.active) return;
    if (!hasPlayableMedia(state.media)) return;
    try {
      const res = await this._api('POST', `/v1/rooms/${this.session.code}/snapshot`, { type: 'SNAPSHOT', state });
      if (res.data) await this._onEnvelope(res.data);
    } catch (error) {
      if (error.status === 403 && error.code === 'controller_not_active') {
        this.follow = true;
        this._forceSync = true;
      }
    }
  }

  // ---------------- follower drift correction ----------------

  async _syncTick() {
    if (!this.isJoined() || !this.room || !this.room.playback) return;
    const playback = this.room.playback;
    const me = this.myId();
    const shouldFollow = this._forceSync || this.room.controllerId !== me;
    if (!shouldFollow) return;
    if (this._reconciling) return;
    if (playback.idle) {
      const local = this.adapter.getLocalPlayback();
      if (local && local.active) {
        this._reconciling = true;
        try {
          if (local.playing) await this.adapter.pauseLocal();
          await this.adapter.stopLocalIfActive();
        } catch (e) { /* ignore */ }
        finally { this._reconciling = false; }
      }
      this._forceSync = false;
      return;
    }
    if (!hasPlayableMedia(playback.media)) return;
    const nowServer = Date.now() + this.serverOffsetMs;
    const speed = playback.speed || 1;
    const target = playback.positionMs + (playback.playing ? Math.max(0, nowServer - playback.updatedAt) * speed : 0);
    const local = this.adapter.getLocalPlayback();
    const active = !!(local && local.active);
    if (!active || !sameEpisode(local.media, playback.media)) {
      this._reconciling = true;
      this._mediaLoading = true;
      try {
        await this.adapter.loadRemoteMedia(playback.media, {
          positionMs: Math.round(target),
          playing: !!playback.playing,
          speed,
        });
        this._forceSync = false;
        this._correcting = false;
      } catch (error) {
        this._notice('error', '加载房间影片失败：' + (error.message || error));
      } finally {
        this._mediaLoading = false;
        this._reconciling = false;
      }
      return;
    }
    if (local.status === 'loading') return;
    this._reconciling = true;
    try {
      const drift = target - local.positionMs;
      const baseSpeed = speed;
      if (!playback.playing) {
        if (local.playing) await this.adapter.pauseLocal();
        if (Math.abs(drift) > 300) await this.adapter.seekLocal(Math.max(0, target));
        this._correcting = false;
        if (Math.abs(local.speed - baseSpeed) > 0.001) await this.adapter.setSpeedLocal(baseSpeed);
      } else {
        if (!local.playing) await this.adapter.resumeLocal();
        if (Math.abs(drift) > 1500) {
          await this.adapter.seekLocal(Math.max(0, target));
          this._correcting = true;
          if (Math.abs(local.speed - baseSpeed) > 0.001) await this.adapter.setSpeedLocal(baseSpeed);
        } else if (this._correcting) {
          if (Math.abs(drift) <= 80) {
            this._correcting = false;
            if (Math.abs(local.speed - baseSpeed) > 0.001) await this.adapter.setSpeedLocal(baseSpeed);
          } else if (Math.abs(drift) > MEASURE_DEBOUNCE) {
            const adj = Math.max(-0.08, Math.min(0.08, drift / 16000));
            const targetSpeed = Math.round(baseSpeed * (1 + adj) * 1000) / 1000;
            if (Math.abs(local.speed - targetSpeed) > 0.001) await this.adapter.setSpeedLocal(targetSpeed);
          }
        } else if (Math.abs(drift) > 200) {
          this._correcting = true;
          const adj = Math.max(-0.08, Math.min(0.08, drift / 16000));
          const targetSpeed = Math.round(baseSpeed * (1 + adj) * 1000) / 1000;
          if (Math.abs(local.speed - targetSpeed) > 0.001) await this.adapter.setSpeedLocal(targetSpeed);
        } else if (Math.abs(local.speed - baseSpeed) > 0.01) {
          await this.adapter.setSpeedLocal(baseSpeed);
        }
      }
      if (this._forceSync) this._forceSync = false;
    } catch (error) {
      /* transient mpv errors are fine; retry next tick */
    } finally {
      this._reconciling = false;
    }
  }
}

module.exports = {
  PartyClient,
  normalizePlayback,
  normalizeRoom,
  sameEpisode,
  hasPlayableMedia,
  normalizeRoomCode,
  isValidRoomCode,
  ROOM_ALPHABET,
};

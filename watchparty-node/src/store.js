'use strict';
// 房间存储：JSON 文件持久化（原子写 + 备份回滚），语义对齐
// Go watchparty-server internal/store/store.go（rooms / participants /
// playback_controllers / messages，sequence、media_epoch、TTL 回收等）。
const fs = require('fs');
const path = require('path');
const { MaxParticipants, MaxMessages, normalizePlayback } = require('./model');

class StoreError extends Error {
  constructor(code, message) { super(message); this.code = code; this.name = 'StoreError'; }
}
const ErrNotFound = (m = 'not found') => new StoreError('not_found', m);
const ErrRoomFull = () => new StoreError('room_full', 'Room is full');
const ErrControlRequired = () => new StoreError('controller_required', 'Playback control permission is required');
const ErrControllerNotActive = () => new StoreError('controller_not_active', 'Only the active controller can publish playback snapshots');
const ErrHostControlRequired = () => new StoreError('host_control_required', 'The host always has playback control');

class Store {
  constructor(dbPath) {
    this.dbPath = dbPath;
    this.data = { rooms: {}, participants: {}, controllers: {}, messages: {} };
    this._seq = 0; // 仅用于消息排序与随机码（非房间 sequence）
  }

  load() {
    if (fs.existsSync(this.dbPath)) {
      try {
        const raw = JSON.parse(fs.readFileSync(this.dbPath, 'utf8'));
        this.data = Object.assign({ rooms: {}, participants: {}, controllers: {}, messages: {} }, raw);
        return;
      } catch (e) {
        // 损坏则尝试备份
        const bak = this.dbPath + '.bak';
        if (fs.existsSync(bak)) {
          try {
            const raw = JSON.parse(fs.readFileSync(bak, 'utf8'));
            this.data = Object.assign({ rooms: {}, participants: {}, controllers: {}, messages: {} }, raw);
            console.warn('[store] 主数据库损坏，已从备份恢复:', e.message);
            return;
          } catch (e2) { /* fallthrough */ }
        }
        console.error('[store] 数据库损坏且无可用备份，将重建:', e.message);
        this.data = { rooms: {}, participants: {}, controllers: {}, messages: {} };
      }
    }
    this.persist();
  }

  persist() {
    const dir = path.dirname(this.dbPath);
    fs.mkdirSync(dir, { recursive: true });
    const tmp = this.dbPath + '.tmp';
    const json = JSON.stringify(this.data);
    fs.writeFileSync(tmp, json, 'utf8');
    if (fs.existsSync(this.dbPath)) {
      // copyFileSync 在部分内核安全策略下会 EPERM（copy_file_range 被拦截），
      // 失败时退化为普通读写字节复制，避免备份失败导致整个请求 500。
      try {
        fs.copyFileSync(this.dbPath, this.dbPath + '.bak');
      } catch (e) {
        fs.writeFileSync(this.dbPath + '.bak', fs.readFileSync(this.dbPath));
      }
    }
    fs.renameSync(tmp, this.dbPath);
  }

  _room(code) {
    const r = this.data.rooms[code];
    if (!r || r.closed) throw ErrNotFound('room_not_found');
    return r;
  }
  room(code) { return clone(this._room(code)); }
  roomSafe(code) { try { return this.room(code); } catch (e) { return null; } }
  participantSafe(roomCode, id) { try { return this.participant(roomCode, id); } catch (e) { return null; } }
  activeRooms() {
    return Object.values(this.data.rooms).filter(r => !r.closed).map(clone);
  }

  createRoom(room, host) {
    if (this.data.rooms[room.code]) {
      const e = new Error('constraint failed');
      e.isConstraint = true;
      throw e;
    }
    if (room.playback.playing) room.playbackIdleSince = 0;
    else if (!(room.playbackIdleSince > 0)) room.playbackIdleSince = room.playback.updatedAt || room.createdAt;
    this.data.rooms[room.code] = clone(room);
    this.data.participants[room.code] = {};
    this.data.controllers[room.code] = [];
    this.data.messages[room.code] = [];
    this._insertParticipant(room.code, host);
    this.persist();
  }

  _insertParticipant(roomCode, p) {
    this.data.participants[roomCode][p.id] = clone(p);
  }

  upsertParticipant(p, maxActive = MaxParticipants) {
    const roomCode = p.roomCode;
    const byDevice = Object.values(this.data.participants[roomCode] || {})
      .find(q => q.deviceId === p.deviceId);
    if (byDevice) {
      if (!byDevice.active) this._checkRoomNotFull(roomCode, maxActive);
      const existing = byDevice;
      existing.nickname = p.nickname;
      existing.lastSeenAt = p.lastSeenAt;
      existing.active = true;
      existing.micBlocked = !!existing.micBlocked;
      this.persist();
      return clone(existing);
    }
    this._checkRoomNotFull(roomCode, maxActive);
    this._insertParticipant(roomCode, p);
    this.persist();
    return clone(p);
  }

  _checkRoomNotFull(roomCode, maxActive) {
    const active = Object.values(this.data.participants[roomCode] || {}).filter(q => q.active).length;
    if (active >= maxActive) throw ErrRoomFull();
  }

  participant(roomCode, id) {
    const p = (this.data.participants[roomCode] || {})[id];
    if (!p) throw ErrNotFound('participant_not_found');
    const room = this._room(roomCode);
    const out = clone(p);
    out.canControl = p.id === room.hostId || (this.data.controllers[roomCode] || []).includes(p.id);
    return out;
  }

  participants(roomCode, activeOnly = false) {
    const list = Object.values(this.data.participants[roomCode] || {});
    const room = this.data.rooms[roomCode];
    const out = [];
    for (const p of list) {
      if (activeOnly && !p.active) continue;
      const c = clone(p);
      c.canControl = room ? (p.id === room.hostId || (this.data.controllers[roomCode] || []).includes(p.id)) : false;
      out.push(c);
    }
    out.sort((a, b) => (a.joinedAt - b.joinedAt) || (a.id < b.id ? -1 : a.id > b.id ? 1 : 0));
    return out;
  }

  heartbeat(roomCode, id, now) {
    const room = this.data.rooms[roomCode];
    const p = room && (this.data.participants[roomCode] || {})[id];
    if (!room || room.closed || !p) throw ErrNotFound();
    p.active = true;
    p.lastSeenAt = now;
    room.emptySince = 0;
    room.expiresAt = now + 10 * 60 * 1000;
    this.persist();
  }

  setParticipantActive(roomCode, id, active, now) {
    const p = (this.data.participants[roomCode] || {})[id];
    if (!p) throw ErrNotFound();
    p.active = active;
    p.lastSeenAt = now;
    if (!active) {
      const list = this.data.controllers[roomCode] || [];
      const idx = list.indexOf(id);
      if (idx !== -1) list.splice(idx, 1);
    }
    this.persist();
  }

  markStale(before) {
    for (const roomCode of Object.keys(this.data.participants)) {
      const room = this.data.rooms[roomCode];
      if (!room || room.closed) continue;
      const list = this.data.controllers[roomCode] || [];
      const staleIds = Object.values(this.data.participants[roomCode])
        .filter(p => p.active && p.lastSeenAt < before)
        .map(p => p.id);
      for (const id of staleIds) {
        const idx = list.indexOf(id);
        if (idx !== -1) list.splice(idx, 1);
        const p = this.data.participants[roomCode][id];
        if (p) p.active = false;
      }
    }
    if (Object.keys(this.data.rooms).length) this.persist();
  }

  setMicBlocked(roomCode, id, blocked) {
    const p = (this.data.participants[roomCode] || {})[id];
    if (!p) throw ErrNotFound();
    p.micBlocked = !!blocked;
    this.persist();
  }

  setAuthority(roomCode, hostID, controllerID) {
    this._ensureController(roomCode, controllerID);
    const room = this._room(roomCode);
    room.hostId = hostID;
    room.controllerId = controllerID;
    room.sequence += 1;
    this.persist();
    return clone(room);
  }

  setController(roomCode, controllerID) {
    this._ensureController(roomCode, controllerID);
    const room = this._room(roomCode);
    room.controllerId = controllerID;
    room.sequence += 1;
    this.persist();
    return clone(room);
  }

  setPlaybackControl(roomCode, participantID, granted) {
    const room = this._room(roomCode);
    if (!granted && participantID === room.hostId) throw ErrHostControlRequired();
    const list = this.data.controllers[roomCode] || [];
    const idx = list.indexOf(participantID);
    let changed = false;
    if (granted && idx === -1) { list.push(participantID); changed = true; }
    if (!granted && idx !== -1) { list.splice(idx, 1); changed = true; }
    let controllerId = room.controllerId;
    if (!granted && participantID === controllerId) controllerId = room.hostId;
    if (!changed && controllerId === room.controllerId) return clone(room);
    room.controllerId = controllerId;
    room.sequence += 1;
    this.persist();
    return clone(room);
  }

  _ensureController(roomCode, participantID) {
    const list = this.data.controllers[roomCode] || [];
    if (!list.includes(participantID)) list.push(participantID);
  }

  applyPlayback(roomCode, participantID, state, mediaChanged, reliable, now = Date.now()) {
    const room = this._room(roomCode);
    const p = (this.data.participants[roomCode] || {})[participantID];
    if (!p || !p.active) throw ErrControlRequired();
    const canControl = participantID === room.hostId || (this.data.controllers[roomCode] || []).includes(participantID);
    if (reliable) {
      if (!canControl) throw ErrControlRequired();
      room.controllerId = participantID;
    } else if (room.controllerId !== participantID) {
      throw ErrControllerNotActive();
    }
    state = normalizePlayback(state, now);
    if (!mediaChanged) {
      state.media = clone(room.playback.media);
    }
    const delta = mediaChanged ? 1 : 0;
    let idleSince = room.playbackIdleSince;
    if (state.playing) idleSince = 0;
    else if (room.playback.playing || !(idleSince > 0)) idleSince = state.updatedAt;
    room.playback = state;
    room.playbackIdleSince = idleSince;
    room.sequence += 1;
    room.mediaEpoch += delta;
    this.persist();
    return { room: clone(room), state: clone(state) };
  }

  touchSequence(roomCode) {
    const room = this._room(roomCode);
    room.sequence += 1;
    this.persist();
    return clone(room);
  }

  setSourceBundle(roomCode, bundle) {
    const room = this._room(roomCode);
    room.sourceBundle = bundle ? clone(bundle) : null;
    room.sequence += 1;
    this.persist();
    return clone(room);
  }

  snapshot(code) {
    const room = this._room(code);
    return {
      room: clone(room),
      participants: this.participants(code, true),
      messages: (this.data.messages[code] || []).map(clone),
    };
  }

  addMessage(m) {
    if (!this.data.rooms[m.roomCode] || this.data.rooms[m.roomCode].closed) throw ErrNotFound();
    const list = this.data.messages[m.roomCode] || (this.data.messages[m.roomCode] = []);
    list.push(clone(m));
    while (list.length > MaxMessages) list.shift();
    this.persist();
  }

  messages(roomCode) {
    return (this.data.messages[roomCode] || []).map(clone);
  }

  deleteRoom(code) {
    if (!this.data.rooms[code]) throw ErrNotFound();
    delete this.data.rooms[code];
    delete this.data.participants[code];
    delete this.data.controllers[code];
    delete this.data.messages[code];
    this.persist();
  }

  reconcileEmpty(roomCode, now, ttlMs) {
    const room = this._room(roomCode);
    const count = Object.values(this.data.participants[roomCode] || {}).filter(p => p.active).length;
    if (count > 0) {
      room.emptySince = 0;
      room.expiresAt = now + ttlMs;
    } else {
      if (!(room.emptySince > 0)) room.emptySince = now;
      if (!(room.expiresAt > 0)) room.expiresAt = now + ttlMs;
    }
    this.persist();
    return clone(room);
  }

  debugCounts(code) {
    const p = Object.values(this.data.participants[code] || {}).length;
    const m = (this.data.messages[code] || []).length;
    return { participants: p, messages: m };
  }
}

function clone(v) { return v == null ? v : JSON.parse(JSON.stringify(v)); }

module.exports = {
  Store, StoreError,
  ErrNotFound, ErrRoomFull, ErrControlRequired, ErrControllerNotActive, ErrHostControlRequired,
};
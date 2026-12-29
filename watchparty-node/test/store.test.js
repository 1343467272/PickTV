'use strict';
const { test } = require('node:test');
const assert = require('node:assert');
const path = require('path');
const { tmpDir } = require('./helpers');
const { Store, ErrControlRequired, ErrControllerNotActive, ErrHostControlRequired } = require('../src/store');

function mkStore() {
  const s = new Store(path.join(tmpDir('store'), 'db.json'));
  s.load();
  return s;
}
function room(code, hostId) {
  const now = Date.now();
  return {
    code, livekitRoom: 'wp_' + code.toLowerCase() + '_x', hostId, controllerId: hostId, sequence: 1, mediaEpoch: 1,
    playback: { media: { siteKey: 's', vodId: 'v', url: 'http://example.com/a.m3u8' }, positionMs: 0, durationMs: 0, playing: false, speed: 1, updatedAt: now },
    sourceBundle: null, createdAt: now, emptySince: 0, playbackIdleSince: now, expiresAt: now + 600000, closed: false,
  };
}
function part(id, code, device) {
  const now = Date.now();
  return { id, roomCode: code, deviceId: device, nickname: id, joinedAt: now, lastSeenAt: now, active: true, micBlocked: false };
}

test('create room + participant + upsert by device', () => {
  const s = mkStore();
  s.createRoom(room('ABC123', 'p_host'), part('p_host', 'ABC123', 'device-0001'));
  assert.equal(s.room('ABC123').hostId, 'p_host');
  const again = s.upsertParticipant(part('p_newid', 'ABC123', 'device-0001'));
  assert.equal(again.id, 'p_host', '同一设备重入应复用原参与人');
  assert.equal(again.active, true);
  assert.throws(() => s.room('NOPE'), (e) => e.code === 'not_found');
});

test('room full (max 50)', () => {
  const s = mkStore();
  const code = 'ABC123';
  s.createRoom(room(code, 'p_host'), part('p_host', code, 'device-0000'));
  for (let i = 0; i < 49; i++) s.upsertParticipant(part('p_' + i, code, 'device-' + String(1000 + i)));
  assert.throws(() => s.upsertParticipant(part('p_x', code, 'device-x999')), (e) => e.code === 'room_full');
});

test('applyPlayback: reliable needs control; snapshot needs controller', () => {
  const s = mkStore();
  const code = 'ABC123';
  s.createRoom(room(code, 'p_host'), part('p_host', code, 'device-0001'));
  s.upsertParticipant(part('p_b', code, 'device-0002'));
  const st = { media: { siteKey: 's', vodId: 'v' }, positionMs: 1000, durationMs: 60000, playing: true, speed: 1 };
  // B 未授权可靠命令
  assert.throws(() => s.applyPlayback(code, 'p_b', st, false, true), (e) => e.code === 'controller_required');
  // host 可靠命令成功，成为控制器
  const r = s.applyPlayback(code, 'p_host', st, false, true);
  assert.equal(r.room.controllerId, 'p_host');
  assert.equal(r.state.playing, true);
  // 非控制器的快照被拒
  assert.throws(() => s.applyPlayback(code, 'p_b', Object.assign({}, st), false, false), (e) => e.code === 'controller_not_active');
  // 授权 B 后 B 可靠命令成功，B 成为控制器
  s.setPlaybackControl(code, 'p_b', true);
  const r2 = s.applyPlayback(code, 'p_b', Object.assign({}, st, { positionMs: 5000 }), false, true);
  assert.equal(r2.room.controllerId, 'p_b');
  // B（控制器）快照成功
  const r3 = s.applyPlayback(code, 'p_b', Object.assign({}, st, { positionMs: 9000 }), false, false);
  assert.equal(r3.state.positionMs, 9000);
});

test('mediaChanged bumps mediaEpoch and replaces media', () => {
  const s = mkStore();
  const code = 'ABC123';
  s.createRoom(room(code, 'p_host'), part('p_host', code, 'device-0001'));
  const before = s.room(code).mediaEpoch;
  const st = { media: { siteKey: 's2', vodId: 'v2', url: 'http://example.com/b.m3u8' }, positionMs: 0, durationMs: 0, playing: true, speed: 1 };
  const r = s.applyPlayback(code, 'p_host', st, true, true);
  assert.equal(r.room.mediaEpoch, before + 1);
  assert.equal(r.room.playback.media.vodId, 'v2');
  // 非 mediaChanged 保留原 media
  const r2 = s.applyPlayback(code, 'p_host', Object.assign({}, st, { positionMs: 100 }), false, true);
  assert.equal(r2.room.playback.media.vodId, 'v2');
});

test('host control cannot be revoked', () => {
  const s = mkStore();
  const code = 'ABC123';
  s.createRoom(room(code, 'p_host'), part('p_host', code, 'device-0001'));
  assert.throws(() => s.setPlaybackControl(code, 'p_host', false), (e) => e.code === 'host_control_required');
});

test('messages capped at 100', () => {
  const s = mkStore();
  const code = 'ABC123';
  s.createRoom(room(code, 'p_host'), part('p_host', code, 'device-0001'));
  for (let i = 0; i < 105; i++) {
    s.addMessage({ id: 'm_' + i, roomCode: code, participantId: 'p_host', nickname: 'n', text: 'msg' + i, createdAt: 1000 + i });
  }
  const msgs = s.messages(code);
  assert.equal(msgs.length, 100);
  assert.equal(msgs[0].text, 'msg5');
});

test('markStale deactivates stale and drops controllers; heartbeat refreshes', () => {
  const s = mkStore();
  const code = 'ABC123';
  const now = Date.now();
  s.createRoom(room(code, 'p_host'), part('p_host', code, 'device-0001'));
  s.createRoom(room('DEF456', 'p_h2'), part('p_h2', 'DEF456', 'device-0002'));
  s.upsertParticipant(part('p_b', code, 'device-0003'));
  s.setPlaybackControl(code, 'p_b', true);
  s.heartbeat(code, 'p_host', now - 1000);
  s.heartbeat(code, 'p_b', now - 40000); // 过期
  s.markStale(now - 30000);
  const ps = s.participants(code, true);
  assert.equal(ps.length, 1);
  assert.equal(ps[0].id, 'p_host');
  assert.equal(s.participant(code, 'p_b').active, false);
  assert.equal(s.participant(code, 'p_b').canControl, false);
});

test('reconcileEmpty sets emptySince/expiresAt', () => {
  const s = mkStore();
  const code = 'ABC123';
  const now = Date.now();
  s.createRoom(room(code, 'p_host'), part('p_host', code, 'device-0001'));
  s.setParticipantActive(code, 'p_host', false, now);
  const r = s.reconcileEmpty(code, now, 600000);
  assert.ok(r.emptySince > 0);
  assert.equal(r.expiresAt, now + 600000);
  s.upsertParticipant(part('p_b', code, 'device-0002'));
  const r2 = s.reconcileEmpty(code, now, 600000);
  assert.equal(r2.emptySince, 0);
});

test('authority reconcile: host gone -> next controller', () => {
  const s = mkStore();
  const code = 'ABC123';
  s.createRoom(room(code, 'p_host'), part('p_host', code, 'device-0001'));
  s.upsertParticipant(part('p_b', code, 'device-0002'));
  s.setPlaybackControl(code, 'p_b', true);
  s.setParticipantActive(code, 'p_host', false, Date.now());
  const r = s.setAuthority(code, 'p_b', 'p_b');
  assert.equal(r.hostId, 'p_b');
  assert.equal(r.controllerId, 'p_b');
});
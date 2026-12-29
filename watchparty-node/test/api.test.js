'use strict';
const { test, before, after } = require('node:test');
const assert = require('node:assert');
const { startServer, deviceId, wsConnect, wait } = require('./helpers');

let srv, port;
let host = null;   // 房主会话
let member = null; // 加入者会话

before(async () => {
  const r = await startServer();
  srv = r.info; port = r.port;
});

after(async () => { await stopServer(); });

async function stopServer() {
  const { stop } = require('../index');
  await stop();
}

const client = require('./client');
async function api(method, url, body, token) {
  return client.api('http://127.0.0.1:' + port, method, url, body, token);
}

test('healthz and time', async () => {
  const h = await api('GET', '/healthz');
  assert.equal(h.status, 200);
  assert.equal(h.data.status, 'ok');
  assert.equal(h.data.version, 1);
  const t = await api('GET', '/v1/time');
  assert.equal(t.status, 200);
  assert.ok(typeof t.data.serverTime === 'number');
});

test('create room validations', async () => {
  const badKey = await api('POST', '/v1/rooms', { createKey: 'nope', nickname: 'a', deviceID: deviceId(), media: { url: 'http://example.com/a.m3u8' } });
  assert.equal(badKey.status, 403);
  const noMedia = await api('POST', '/v1/rooms', { createKey: 'test-key', nickname: 'a', deviceID: deviceId(), media: { title: 'x' } });
  assert.equal(noMedia.status, 400);
  const badNick = await api('POST', '/v1/rooms', { createKey: 'test-key', nickname: '', deviceID: deviceId(), media: { url: 'http://example.com/a.m3u8' } });
  assert.equal(badNick.status, 400);
});

test('create + join + snapshot flow', async () => {
  const media = { url: 'http://example.com/tv.m3u8', title: '测试片', episodes: [{ name: '第1集', url: 'http://example.com/1.m3u8' }, { name: '第2集', url: 'http://example.com/2.m3u8' }], episodeIndex: 0 };
  const c = await api('POST', '/v1/rooms', { createKey: 'test-key', nickname: '房主', deviceID: deviceId(), media });
  assert.equal(c.status, 201, JSON.stringify(c.data));
  host = c.data;
  assert.equal(host.roomCode.length, 6);
  assert.ok(host.sessionToken);
  assert.equal(host.snapshot.room.playback.media.url, 'http://example.com/tv.m3u8');

  const j = await api('POST', '/v1/rooms/' + host.roomCode + '/join', { nickname: '成员A', deviceID: deviceId() });
  assert.equal(j.status, 200);
  member = j.data;

  const snap = await api('GET', '/v1/rooms/' + host.roomCode, null, host.sessionToken);
  assert.equal(snap.status, 200);
  assert.equal(snap.data.participants.length, 2);

  const noAuth = await api('GET', '/v1/rooms/' + host.roomCode);
  assert.equal(noAuth.status, 401);
  const badRoom = await api('POST', '/v1/rooms/ZZZZZZ/join', { nickname: 'x', deviceID: deviceId() });
  assert.equal(badRoom.status, 404);
});

test('playback permissions and control transfer', async () => {
  const media = { url: 'http://example.com/tv.m3u8' };
  const c = await api('POST', '/v1/rooms', { createKey: 'test-key', nickname: '房主2', deviceID: deviceId(), media });
  const room = c.data; const code = room.roomCode;
  const m = await api('POST', '/v1/rooms/' + code + '/join', { nickname: '成员2', deviceID: deviceId() });
  const state = { media, positionMs: 0, durationMs: 600000, playing: true, speed: 1 };

  // 未授权成员可靠命令 → 403
  const denied = await api('POST', '/v1/rooms/' + code + '/playback', { type: 'PLAY', state }, m.data.sessionToken);
  assert.equal(denied.status, 403);
  // 房主 PLAY → 200，成为控制器
  const ok = await api('POST', '/v1/rooms/' + code + '/playback', { type: 'PLAY', state }, room.sessionToken);
  assert.equal(ok.status, 200);
  assert.equal(ok.data.type, 'PLAY');
  // 成员快照 → 控制器不是他 → 403
  const snapDenied = await api('POST', '/v1/rooms/' + code + '/snapshot', { state }, m.data.sessionToken);
  assert.equal(snapDenied.status, 403);
  // 房主授权成员控制
  const grant = await api('PUT', '/v1/rooms/' + code + '/controllers/' + m.data.participantId, { participantId: m.data.participantId }, room.sessionToken);
  assert.equal(grant.status, 204);
  // 成员可靠命令 → 200，成员成为控制器
  const ok2 = await api('POST', '/v1/rooms/' + code + '/playback', { type: 'SEEK', state: Object.assign({}, state, { positionMs: 30000 }) }, m.data.sessionToken);
  assert.equal(ok2.status, 200);
  const snap = await api('GET', '/v1/rooms/' + code, null, room.sessionToken);
  assert.equal(snap.data.room.controllerId, m.data.participantId);
  // 成员快照（现在是控制器）→ 200
  const snapOk = await api('POST', '/v1/rooms/' + code + '/snapshot', { state: Object.assign({}, state, { positionMs: 35000 }) }, m.data.sessionToken);
  assert.equal(snapOk.status, 200);
  assert.equal(snapOk.data.payload.positionMs, 35000);
  // 收回控制 → 控制器回房主
  const deny = await api('DELETE', '/v1/rooms/' + code + '/controllers/' + m.data.participantId, { participantId: m.data.participantId }, room.sessionToken);
  assert.equal(deny.status, 204);
  const snap2 = await api('GET', '/v1/rooms/' + code, null, room.sessionToken);
  assert.equal(snap2.data.room.controllerId, room.participantId);
});

test('chat validations and delivery', async () => {
  const bad = await api('POST', '/v1/rooms/' + host.roomCode + '/chat', { text: '   ' }, host.sessionToken);
  assert.equal(bad.status, 400);
  const long = await api('POST', '/v1/rooms/' + host.roomCode + '/chat', { text: 'x'.repeat(501) }, host.sessionToken);
  assert.equal(long.status, 400);
  const ok = await api('POST', '/v1/rooms/' + host.roomCode + '/chat', { text: '大家好' }, host.sessionToken);
  assert.equal(ok.status, 201);
  assert.equal(ok.data.text, '大家好');
  const snap = await api('GET', '/v1/rooms/' + host.roomCode, null, member.sessionToken);
  assert.ok(snap.data.messages.some((m) => m.text === '大家好'));
});

test('sources: host only, URL validation', async () => {
  const media = { url: 'http://example.com/tv.m3u8' };
  const c = await api('POST', '/v1/rooms', { createKey: 'test-key', nickname: '房主3', deviceID: deviceId(), media });
  const room = c.data; const code = room.roomCode;
  const m = await api('POST', '/v1/rooms/' + code + '/join', { nickname: '成员3', deviceID: deviceId() });
  const denied = await api('PUT', '/v1/rooms/' + code + '/sources', { sourceBundle: { version: 1, vodConfigUrl: 'https://cfg.example.com/a.json' } }, m.data.sessionToken);
  assert.equal(denied.status, 403);
  const badUrl = await api('PUT', '/v1/rooms/' + code + '/sources', { sourceBundle: { version: 1, vodConfigUrl: 'http://localhost/a.json' } }, room.sessionToken);
  assert.equal(badUrl.status, 400);
  const ok = await api('PUT', '/v1/rooms/' + code + '/sources', { sourceBundle: { version: 1, vodConfigUrl: 'https://cfg.example.com/a.json' } }, room.sessionToken);
  assert.equal(ok.status, 200);
  assert.equal(ok.data.sourceBundle.vodConfigUrl, 'https://cfg.example.com/a.json');
});

test('controller transfer and moderation require host', async () => {
  const media = { url: 'http://example.com/tv.m3u8' };
  const c = await api('POST', '/v1/rooms', { createKey: 'test-key', nickname: '房主4', deviceID: deviceId(), media });
  const room = c.data; const code = room.roomCode;
  const m = await api('POST', '/v1/rooms/' + code + '/join', { nickname: '成员4', deviceID: deviceId() });
  const denied = await api('POST', '/v1/rooms/' + code + '/controller', { participantId: room.participantId }, m.data.sessionToken);
  assert.equal(denied.status, 403);
  const transfer = await api('POST', '/v1/rooms/' + code + '/controller', { participantId: m.data.participantId }, room.sessionToken);
  assert.equal(transfer.status, 200);
  assert.equal(transfer.data.controllerId, m.data.participantId);
  const modDenied = await api('POST', '/v1/rooms/' + code + '/moderation', { participantId: m.data.participantId, action: 'kick' }, m.data.sessionToken);
  assert.equal(modDenied.status, 403);
  const kick = await api('POST', '/v1/rooms/' + code + '/moderation', { participantId: m.data.participantId, action: 'kick' }, room.sessionToken);
  assert.equal(kick.status, 204);
  const snap = await api('GET', '/v1/rooms/' + code, null, room.sessionToken);
  assert.equal(snap.data.participants.length, 1);
});

test('leave marks inactive; host close deletes room', async () => {
  const media = { url: 'http://example.com/tv.m3u8' };
  const c = await api('POST', '/v1/rooms', { createKey: 'test-key', nickname: '房主5', deviceID: deviceId(), media });
  const room = c.data; const code = room.roomCode;
  const m = await api('POST', '/v1/rooms/' + code + '/join', { nickname: '成员5', deviceID: deviceId() });
  const leave = await api('POST', '/v1/rooms/' + code + '/leave', {}, m.data.sessionToken);
  assert.equal(leave.status, 204);
  await wait(50);
  const snap = await api('GET', '/v1/rooms/' + code, null, room.sessionToken);
  assert.equal(snap.data.participants.length, 1);
  const close = await api('DELETE', '/v1/rooms/' + code, {}, room.sessionToken);
  assert.equal(close.status, 204);
  const gone = await api('GET', '/v1/rooms/' + code, null, room.sessionToken);
  assert.equal(gone.status, 401); // 会话失效（房间已删）
});

test('websocket broadcasts chat & playback envelopes', async () => {
  const media = { url: 'http://example.com/wsm.m3u8' };
  const c = await api('POST', '/v1/rooms', { createKey: 'test-key', nickname: '主播', deviceID: deviceId(), media });
  const room = c.data; const code = room.roomCode;

  const got = [];
  const client = await wsConnect({ port, onMessage: (t) => got.push(JSON.parse(t)) });
  client.send(JSON.stringify({ type: 'hello', sessionToken: room.sessionToken }));
  await wait(100);

  const state = { media, positionMs: 10000, durationMs: 600000, playing: true, speed: 1 };
  const pb = await api('POST', '/v1/rooms/' + code + '/playback', { type: 'PLAY', state }, room.sessionToken);
  assert.equal(pb.status, 200);
  const ch = await api('POST', '/v1/rooms/' + code + '/chat', { text: 'ws 你好' }, room.sessionToken);
  assert.equal(ch.status, 201);
  await wait(200);

  const types = got.filter((e) => e.roomId === code).map((e) => e.type);
  assert.ok(types.includes('PLAY'), '应有 PLAY 信封: ' + JSON.stringify(types));
  assert.ok(types.includes('CHAT'), '应有 CHAT 信封: ' + JSON.stringify(types));
  const chatEnv = got.find((e) => e.type === 'CHAT');
  assert.equal(chatEnv.payload.text, 'ws 你好');
  client.close();
});
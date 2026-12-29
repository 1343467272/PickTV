'use strict';
// 领域模型与常量：对齐 Go internal/model/model.go。
const ProtocolVersion = 1;
const SourceVersion = 1;
const MaxParticipants = 50;
const MaxMessages = 100;
const MaxMessageRunes = 500;

function normalizePlayback(state, nowMs = Date.now()) {
  const s = {
    media: state.media || {},
    positionMs: Math.max(0, Number(state.positionMs) || 0),
    durationMs: Math.max(0, Number(state.durationMs) || 0),
    playing: !!state.playing,
    idle: !!state.idle,
    speed: Number(state.speed),
    updatedAt: nowMs,
  };
  if (!(s.speed >= 0.25 && s.speed <= 4)) s.speed = 1;
  return s;
}

function newEnvelope(kind, room, sender, payload) {
  return {
    version: ProtocolVersion,
    type: kind,
    roomId: room.code,
    mediaEpoch: room.mediaEpoch,
    sequence: room.sequence,
    serverTime: Date.now(),
    senderId: sender,
    payload,
  };
}

module.exports = {
  ProtocolVersion, SourceVersion, MaxParticipants, MaxMessages, MaxMessageRunes,
  normalizePlayback, newEnvelope,
};

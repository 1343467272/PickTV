'use strict';
// 极简 RFC6455 WebSocket 服务端（握手/帧/心跳），零依赖。
// 职责：房间事件总线（按 roomCode 订阅转发 Envelope）+ /ws 升级入口。
const crypto = require('crypto');
const { ClaimsError } = require('./tokens');

function computeAccept(key) {
  return crypto.createHash('sha1').update(key + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11').digest('base64');
}

function encodeFrame(opcode, payload) {
  const data = Buffer.isBuffer(payload) ? payload : Buffer.from(String(payload), 'utf8');
  const len = data.length;
  let header;
  if (len < 126) {
    header = Buffer.from([0x80 | opcode, len]);
  } else if (len < 65536) {
    header = Buffer.alloc(4);
    header[0] = 0x80 | opcode;
    header[1] = 126;
    header.writeUInt16BE(len, 2);
  } else {
    header = Buffer.alloc(10);
    header[0] = 0x80 | opcode;
    header[1] = 127;
    header.writeBigUInt64BE(BigInt(len), 2);
  }
  return Buffer.concat([header, data]);
}

class Connection {
  constructor(socket, onMessage, onClose) {
    this.socket = socket;
    this.onMessage = onMessage;
    this.onClose = onClose;
    this.buffer = Buffer.alloc(0);
    this.alive = true;
    this.rooms = new Set();
    socket.on('data', (chunk) => this._onData(chunk));
    socket.on('error', () => this.destroy());
    socket.on('close', () => this._handleClose());
    socket.on('end', () => {
      if (!this.alive) return;
      this.alive = false;
      try { this.socket.end(); } catch (e) { /* ignore */ }
    });
  }

  _onData(chunk) {
    if (!this.alive) return;
    this.buffer = Buffer.concat([this.buffer, chunk]);
    try {
      while (this.buffer.length >= 2) {
        const b0 = this.buffer[0];
        const b1 = this.buffer[1];
        const fin = (b0 & 0x80) !== 0;
        const opcode = b0 & 0x0f;
        const masked = (b1 & 0x80) !== 0;
        let len = b1 & 0x7f;
        let offset = 2;
        if (len === 126) {
          if (this.buffer.length < 4) return;
          len = this.buffer.readUInt16BE(2);
          offset = 4;
        } else if (len === 127) {
          if (this.buffer.length < 10) return;
          len = Number(this.buffer.readBigUInt64BE(2));
          offset = 10;
        }
        let maskKey = null;
        if (masked) {
          if (this.buffer.length < offset + 4) return;
          maskKey = this.buffer.slice(offset, offset + 4);
          offset += 4;
        }
        if (this.buffer.length < offset + len) return;
        let payload = this.buffer.slice(offset, offset + len);
        this.buffer = this.buffer.slice(offset + len);
        if (maskKey) {
          const unmasked = Buffer.alloc(len);
          for (let i = 0; i < len; i++) unmasked[i] = payload[i] ^ maskKey[i % 4];
          payload = unmasked;
        }
        this._handleFrame(fin, opcode, payload);
      }
    } catch (e) { this.destroy(); }
  }

  _handleFrame(fin, opcode, payload) {
    if (opcode === 0x8) { // close
      this.sendFrame(0x8, payload.length >= 2 ? payload.slice(0, 2) : Buffer.from([0x03, 0xe8]));
      this.destroy();
      return;
    }
    if (opcode === 0x9) { // ping
      this.sendFrame(0xa, payload);
      return;
    }
    if (opcode === 0xa) return; // pong
    if (opcode === 0x1 || opcode === 0x2) { // text / binary
      const text = payload.toString('utf8');
      try { this.onMessage(text); } catch (e) { /* handler errors logged by caller */ }
    }
  }

  sendFrame(opcode, payload) {
    if (!this.alive) return;
    try { this.socket.write(encodeFrame(opcode, payload)); } catch (e) { this.destroy(); }
  }

  sendText(message) {
    this.sendFrame(0x1, typeof message === 'string' ? message : JSON.stringify(message));
  }

  destroy() {
    if (!this.alive) return;
    this.alive = false;
    try { this.socket.destroy(); } catch (e) { /* ignore */ }
    this._handleClose();
  }

  _handleClose() {
    if (this._closed) return;
    this._closed = true;
    this.onClose(this);
  }

  ping() {
    this.sendFrame(0x9, Buffer.alloc(0));
  }
}

// 事件总线：roomCode -> Set<Connection>
class WsBus {
  constructor() {
    this.rooms = new Map();
  }

  subscribe(connection, roomCode) {
    if (!this.rooms.has(roomCode)) this.rooms.set(roomCode, new Set());
    this.rooms.get(roomCode).add(connection);
    connection.rooms.add(roomCode);
  }

  unsubscribe(connection, roomCode) {
    const set = this.rooms.get(roomCode);
    if (set) { set.delete(connection); if (set.size === 0) this.rooms.delete(roomCode); }
    connection.rooms.delete(roomCode);
  }

  unsubscribeAll(connection) {
    for (const roomCode of Array.from(connection.rooms)) this.unsubscribe(connection, roomCode);
  }

  publish(roomCode, envelope) {
    const json = JSON.stringify(envelope);
    const set = this.rooms.get(roomCode);
    if (set) for (const conn of Array.from(set)) conn.sendText(json);
    const fns = this.fnSubs && this.fnSubs.get(roomCode);
    if (fns) for (const fn of Array.from(fns)) { try { fn(envelope); } catch (e) { /* ignore */ } }
  }

  subscribeFn(roomCode, fn) {
    if (!this.fnSubs) this.fnSubs = new Map();
    if (!this.fnSubs.has(roomCode)) this.fnSubs.set(roomCode, new Set());
    this.fnSubs.get(roomCode).add(fn);
    return () => {
      const s = this.fnSubs.get(roomCode);
      if (s) { s.delete(fn); if (s.size === 0) this.fnSubs.delete(roomCode); }
    };
  }

  attach(server) {
    server.on('upgrade', (req, socket, head) => this._upgrade(req, socket, head));
  }

  _upgrade(req, socket, head) {
    const key = req.headers['sec-websocket-key'];
    if (!key) { socket.destroy(); return; }
    const accept = computeAccept(key);
    socket.write(
      'HTTP/1.1 101 Switching Protocols\r\n' +
      'Upgrade: websocket\r\n' +
      'Connection: Upgrade\r\n' +
      'Sec-WebSocket-Accept: ' + accept + '\r\n\r\n'
    );
    if (head && head.length) socket.unshift(head);
    const conn = new Connection(socket, (text) => this._onMessage(conn, text), (c) => {
      this.unsubscribeAll(c);
      if (this.heartbeat) this.heartbeat.detach(c);
    });
    this.conn = conn;
    if (this.heartbeat) this.heartbeat.attach(conn);
  }

  // 由上层（index.js）注入校验与订阅逻辑
  setup(onMessage) {
    this.onMessageCb = onMessage;
  }

  _onMessage(conn, text) {
    try {
      if (this.onMessageCb) this.onMessageCb(conn, text);
    } catch (e) {
      console.error('[ws] message error:', e.message);
    }
  }
}

// 心跳：每 30s 对所有连接发送 ping，剔除失效连接
class Heartbeat {
  constructor(bus, intervalMs = 30000) {
    this.bus = bus;
    this.intervalMs = intervalMs;
    this.conns = new Set();
    this.timer = null;
  }
  attach(conn) { this.conns.add(conn); }
  detach(conn) { this.conns.delete(conn); }
  start() {
    if (this.timer) return;
    this.timer = setInterval(() => {
      for (const conn of Array.from(this.conns)) {
        if (!conn.alive) { this.conns.delete(conn); continue; }
        conn.ping();
      }
    }, this.intervalMs);
    if (this.timer.unref) this.timer.unref();
  }
  stop() { if (this.timer) clearInterval(this.timer); this.timer = null; }
}

module.exports = { WsBus, Heartbeat, Connection, encodeFrame, computeAccept, ClaimsError };
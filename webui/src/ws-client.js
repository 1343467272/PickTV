'use strict';

const crypto = require('crypto');
const http = require('http');
const https = require('https');
const { EventEmitter } = require('events');

/**
 * Zero dependency RFC6455 WebSocket client (text frames + ping/pong + close).
 * Enough for the watchparty event bus and available on Node 18+.
 */
class WsClient extends EventEmitter {
  constructor(url) {
    super();
    this.url = new URL(url);
    this.socket = null;
    this.buffer = Buffer.alloc(0);
    this.fragments = [];
    this.fragmentOpcode = 0;
    this.closed = false;
    this.connected = false;
    this.pingTimer = null;
    this._closeEmitted = false;
  }

  connect() {
    return new Promise((resolve, reject) => {
      const isSecure = this.url.protocol === 'wss:' || this.url.protocol === 'https:';
      const key = crypto.randomBytes(16).toString('base64');
      const expected = crypto.createHash('sha1').update(key + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11').digest('base64');
      const options = {
        hostname: this.url.hostname,
        port: this.url.port || (isSecure ? 443 : 80),
        path: (this.url.pathname || '/') + (this.url.search || ''),
        method: 'GET',
        headers: {
          Connection: 'Upgrade',
          Upgrade: 'websocket',
          'Sec-WebSocket-Key': key,
          'Sec-WebSocket-Version': '13',
        },
        timeout: 10000,
      };
      const transport = isSecure ? https : http;
      const req = transport.request(options);
      let settled = false;
      const fail = (error) => {
        if (settled) return;
        settled = true;
        reject(error);
        this._emitClose();
      };
      req.on('upgrade', (res, socket, head) => {
        if (settled) {
          try { socket.destroy(); } catch (e) { /* ignore */ }
          return;
        }
        const accept = res.headers['sec-websocket-accept'];
        if (accept && accept !== expected) {
          try { socket.destroy(); } catch (e) { /* ignore */ }
          fail(new Error('WebSocket 握手校验失败'));
          return;
        }
        settled = true;
        this.socket = socket;
        this.connected = true;
        socket.setNoDelay(true);
        socket.on('data', (chunk) => this._onData(chunk));
        socket.on('error', () => { /* close follows */ });
        socket.on('close', () => {
          this.connected = false;
          this._emitClose();
        });
        socket.on('end', () => {
          this.connected = false;
          this._emitClose();
        });
        if (head && head.length) this._onData(head);
        this.pingTimer = setInterval(() => {
          if (this.connected) this._sendFrame(0x9, Buffer.alloc(0));
        }, 25000);
        if (this.pingTimer.unref) this.pingTimer.unref();
        this.emit('open');
        resolve();
      });
      req.on('response', (res) => {
        res.resume();
        fail(new Error('WebSocket 握手失败（HTTP ' + res.statusCode + '）'));
      });
      req.on('error', (error) => fail(new Error('WebSocket 连接失败：' + error.message)));
      req.on('timeout', () => {
        req.destroy(new Error('WebSocket 连接超时'));
      });
      req.end();
    });
  }

  _onData(chunk) {
    this.buffer = Buffer.concat([this.buffer, chunk]);
    try {
      while (true) {
        if (this.buffer.length < 2) return;
        const b0 = this.buffer[0];
        const b1 = this.buffer[1];
        const fin = (b0 & 0x80) !== 0;
        const opcode = b0 & 0x0f;
        const masked = (b1 & 0x80) !== 0;
        let length = b1 & 0x7f;
        let offset = 2;
        if (length === 126) {
          if (this.buffer.length < 4) return;
          length = this.buffer.readUInt16BE(2);
          offset = 4;
        } else if (length === 127) {
          if (this.buffer.length < 10) return;
          const big = this.buffer.readBigUInt64BE(2);
          if (big > BigInt(64 * 1024 * 1024)) {
            this.close();
            return;
          }
          length = Number(big);
          offset = 10;
        }
        if (length > 64 * 1024 * 1024) {
          this.close();
          return;
        }
        let maskKey = null;
        if (masked) {
          if (this.buffer.length < offset + 4) return;
          maskKey = this.buffer.subarray(offset, offset + 4);
          offset += 4;
        }
        if (this.buffer.length < offset + length) return;
        let payload = this.buffer.subarray(offset, offset + length);
        this.buffer = this.buffer.subarray(offset + length);
        if (maskKey) {
          const copy = Buffer.allocUnsafe(length);
          for (let i = 0; i < length; i++) copy[i] = payload[i] ^ maskKey[i & 3];
          payload = copy;
        }
        this._handleFrame(fin, opcode, payload);
      }
    } catch (e) {
      this.close();
    }
  }

  _handleFrame(fin, opcode, payload) {
    if (opcode === 0x8) {
      this.close();
      return;
    }
    if (opcode === 0x9) {
      this._sendFrame(0xa, payload);
      return;
    }
    if (opcode === 0xa) return;
    if (opcode === 0x0) {
      if (this.fragmentOpcode) {
        this.fragments.push(payload);
        if (fin) {
          const data = Buffer.concat(this.fragments);
          const op = this.fragmentOpcode;
          this.fragments = [];
          this.fragmentOpcode = 0;
          if (op === 0x1) this.emit('message', data.toString('utf8'));
          else this.emit('binary', data);
        }
      }
      return;
    }
    if (opcode === 0x1 || opcode === 0x2) {
      if (fin) {
        if (opcode === 0x1) this.emit('message', payload.toString('utf8'));
        else this.emit('binary', payload);
      } else {
        this.fragmentOpcode = opcode;
        this.fragments = [payload];
      }
    }
  }

  _encodeFrame(opcode, payload) {
    const data = Buffer.isBuffer(payload) ? payload : Buffer.from(String(payload), 'utf8');
    const length = data.length;
    let header;
    if (length < 126) {
      header = Buffer.allocUnsafe(6);
      header[0] = 0x80 | opcode;
      header[1] = 0x80 | length;
      this._mask(header, 2);
      const masked = Buffer.allocUnsafe(length);
      for (let i = 0; i < length; i++) masked[i] = data[i] ^ header[2 + (i & 3)];
      return Buffer.concat([header, masked]);
    }
    if (length < 65536) {
      header = Buffer.allocUnsafe(8);
      header[0] = 0x80 | opcode;
      header[1] = 0x80 | 126;
      header.writeUInt16BE(length, 2);
      this._mask(header, 4);
      const masked = Buffer.allocUnsafe(length);
      for (let i = 0; i < length; i++) masked[i] = data[i] ^ header[4 + (i & 3)];
      return Buffer.concat([header, masked]);
    }
    header = Buffer.allocUnsafe(14);
    header[0] = 0x80 | opcode;
    header[1] = 0x80 | 127;
    header.writeBigUInt64BE(BigInt(length), 2);
    this._mask(header, 10);
    const masked = Buffer.allocUnsafe(length);
    for (let i = 0; i < length; i++) masked[i] = data[i] ^ header[10 + (i & 3)];
    return Buffer.concat([header, masked]);
  }

  _mask(buffer, offset) {
    const mask = crypto.randomBytes(4);
    mask.copy(buffer, offset);
  }

  _sendFrame(opcode, payload) {
    if (!this.socket || this.socket.destroyed) return;
    try {
      this.socket.write(this._encodeFrame(opcode, payload));
    } catch (e) {
      this.close();
    }
  }

  send(text) {
    if (!this.connected) return false;
    this._sendFrame(0x1, Buffer.from(String(text), 'utf8'));
    return true;
  }

  close() {
    if (this.closed) return;
    this.closed = true;
    this.connected = false;
    if (this.pingTimer) clearInterval(this.pingTimer);
    try {
      if (this.socket && !this.socket.destroyed) {
        this.socket.write(this._encodeFrame(0x8, Buffer.from([0x03, 0xe8])));
      }
    } catch (e) { /* ignore */ }
    try { if (this.socket) this.socket.destroy(); } catch (e) { /* ignore */ }
    this._emitClose();
  }

  _emitClose() {
    if (this._closeEmitted) return;
    this._closeEmitted = true;
    if (this.pingTimer) clearInterval(this.pingTimer);
    this.emit('close');
  }
}

module.exports = { WsClient };

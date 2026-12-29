'use strict';
const net = require('net');
const fs = require('fs');
const os = require('os');
const path = require('path');
const crypto = require('crypto');
const { start, stop } = require('../index');

function tmpDir(name) {
  return fs.mkdtempSync(path.join(os.tmpdir(), 'wp-' + name + '-'));
}

function freePort() {
  return new Promise((resolve, reject) => {
    const srv = net.createServer();
    srv.listen(0, '127.0.0.1', () => { const p = srv.address().port; srv.close(() => resolve(p)); });
    srv.on('error', reject);
  });
}

async function startServer(overrides = {}) {
  const port = await freePort();
  const dataDir = tmpDir('api');
  const info = await start(Object.assign({
    dataDir,
    listenAddr: '127.0.0.1:' + port,
    sessionSecret: 'test-session-secret-0123456789abcdef0123456789',
    createKey: 'test-key',
    publicUrl: 'http://127.0.0.1:' + port,
    peekproDir: tmpDir('peekpro'),
  }, overrides));
  return { info, port, stop, dataDir };
}

let uid = 0;
function deviceId() { uid += 1; return 'test-device-' + String(uid).padStart(4, '0') + '-' + crypto.randomBytes(4).toString('hex'); }

// ---------- 极简 WebSocket 客户端（RFC6455，客户端必须掩码） ----------
function wsConnect({ host = '127.0.0.1', port, pathname = '/ws', onMessage }) {
  return new Promise((resolve, reject) => {
    const key = crypto.randomBytes(16).toString('base64');
    const socket = net.connect(port, host);
    let buffer = Buffer.alloc(0);
    let opened = false;
    const timeout = setTimeout(() => { try { socket.destroy(); } catch (e) { /* ignore */ } reject(new Error('ws connect timeout')); }, 5000);

    function encodeClientFrame(text) {
      const data = Buffer.from(text, 'utf8');
      const mask = crypto.randomBytes(4);
      const masked = Buffer.alloc(data.length);
      for (let i = 0; i < data.length; i++) masked[i] = data[i] ^ mask[i % 4];
      let header;
      if (data.length < 126) header = Buffer.from([0x81, 0x80 | data.length]);
      else { header = Buffer.alloc(4); header[0] = 0x81; header[1] = 0x80 | 126; header.writeUInt16BE(data.length, 2); }
      return Buffer.concat([header, mask, masked]);
    }

    function handleFrames(chunk) {
      buffer = Buffer.concat([buffer, chunk]);
      while (buffer.length >= 2) {
        const b0 = buffer[0], b1 = buffer[1];
        const op = b0 & 0x0f;
        let len = b1 & 0x7f, off = 2;
        if (len === 126) { if (buffer.length < 4) return; len = buffer.readUInt16BE(2); off = 4; }
        else if (len === 127) { if (buffer.length < 10) return; len = Number(buffer.readBigUInt64BE(2)); off = 10; }
        if (buffer.length < off + len) return;
        const payload = buffer.slice(off, off + len);
        buffer = buffer.slice(off + len);
        if (op === 0x1) { try { onMessage(payload.toString('utf8')); } catch (e) { /* ignore */ } }
        else if (op === 0x9) { socket.write(encodeClientFrame('')); }
        else if (op === 0x8) { try { socket.destroy(); } catch (e) { /* ignore */ } }
      }
    }

    socket.on('connect', () => {
      socket.write(
        'GET ' + pathname + ' HTTP/1.1\r\n' +
        'Host: ' + host + ':' + port + '\r\n' +
        'Upgrade: websocket\r\n' +
        'Connection: Upgrade\r\n' +
        'Sec-WebSocket-Key: ' + key + '\r\n' +
        'Sec-WebSocket-Version: 13\r\n\r\n'
      );
    });
    socket.on('data', (chunk) => {
      if (!opened) {
        buffer = Buffer.concat([buffer, chunk]);
        const idx = buffer.indexOf('\r\n\r\n');
        if (idx === -1) return;
        const head = buffer.slice(0, idx).toString('utf8');
        buffer = buffer.slice(idx + 4);
        opened = head.includes(' 101 ');
        clearTimeout(timeout);
        if (!opened) { reject(new Error('ws upgrade failed: ' + head.split('\r\n')[0])); socket.destroy(); return; }
        resolve({
          send: (text) => { if (socket.writable) socket.write(encodeClientFrame(text)); },
          close: () => { try { socket.destroy(); } catch (e) { /* ignore */ } },
        });
        if (buffer.length) handleFrames(buffer); buffer = Buffer.alloc(0);
        return;
      }
      handleFrames(chunk);
    });
    socket.on('error', (e) => { clearTimeout(timeout); reject(e); });
    socket.on('close', () => { clearTimeout(timeout); });
  });
}

function wait(ms) { return new Promise((r) => setTimeout(r, ms)); }

module.exports = { tmpDir, freePort, startServer, deviceId, wsConnect, wait };
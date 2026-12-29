'use strict';
// 可选 LiveKit 集成：铸造访问令牌（HS256 JWT，LiveKit 服务端兼容），
// 并通过 LiveKit RoomService twirp API 向房间发布数据包信封（与 Go
// realtime.Client 的 CreateRoom/DeleteRoom/SetCanPublish/Kick/Broadcast 对应）。
// 未配置 LIVEKIT_* 时所有方法为空操作（Node 原生路径使用 WebSocket）。
const crypto = require('crypto');
const https = require('https');
const http = require('http');
const { b64url } = require('./tokens');

class LiveKit {
  constructor(cfg) {
    this.url = cfg.livekitUrl || '';
    this.apiUrl = (cfg.livekitApiUrl || cfg.livekitUrl || '').replace(/\/+$/, '');
    this.key = cfg.livekitKey || '';
    this.secret = cfg.livekitSecret || '';
    this.enabled = !!(this.url && this.key && this.secret);
  }

  // 服务端 AccessToken（与管理密钥同款 HS256 JWT；包含视频授权）
  serverToken(grants, ttlSec = 300) {
    const now = Math.floor(Date.now() / 1000);
    const header = Buffer.from(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
    const payload = Buffer.from(JSON.stringify({
      iss: this.key, sub: this.key, nbf: now,
      exp: now + ttlSec,
      video: Object.assign({ roomJoin: true, canPublish: false, canSubscribe: true, canPublishData: false }, grants),
    }));
    const unsigned = b64url(header) + '.' + b64url(payload);
    const mac = crypto.createHmac('sha256', this.secret).update(unsigned).digest();
    return unsigned + '.' + b64url(mac);
  }

  token(room, identity, name, canPublish, ttlMs) {
    if (!this.enabled) return '';
    return this.serverToken({
      room, roomJoin: true,
      canPublish: !!canPublish, canSubscribe: true, canPublishData: false,
      canPublishSources: ['microphone'],
    }, Math.ceil(ttlMs / 1000)) + '&name=' + encodeURIComponent(name) + '&identity=' + encodeURIComponent(identity);
  }

  _request(path, body, token) {
    return new Promise((resolve, reject) => {
      let u;
      try { u = new URL(this.apiUrl + path); } catch (e) { reject(e); return; }
      const data = body == null ? undefined : JSON.stringify(body);
      const mod = u.protocol === 'https:' ? https : http;
      const req = mod.request({
        hostname: u.hostname, port: u.port || (u.protocol === 'https:' ? 443 : 80),
        path: u.pathname + u.search, method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Host': u.host,
          ...(token ? { Authorization: 'Bearer ' + token } : {}),
          ...(data ? { 'Content-Length': Buffer.byteLength(data) } : {}),
        },
      }, (res) => {
        let chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () => resolve({ status: res.statusCode, body: Buffer.concat(chunks).toString('utf8') }));
      });
      req.on('error', reject);
      req.setTimeout(8000, () => req.destroy(new Error('livekit timeout')));
      if (data) req.write(data);
      req.end();
    });
  }

  async createRoom(roomName, maxParticipants) {
    if (!this.enabled) return true;
    const token = this.serverToken({ roomAdmin: true });
    const r = await this._request('/twirp/livekit.RoomService/CreateRoom', { name: roomName, maxParticipants, emptyTimeout: 600 }, token);
    return r.status === 200;
  }
  async deleteRoom(roomName) {
    if (!this.enabled) return true;
    const token = this.serverToken({ roomAdmin: true });
    const r = await this._request('/twirp/livekit.RoomService/DeleteRoom', { room: roomName }, token);
    return r.status === 200;
  }
  async broadcast(room, data, reliable) {
    if (!this.enabled) return true;
    const token = this.serverToken({ roomAdmin: true });
    // 与 livekit server-sdk 一致：data 以 base64 编码，kind 0=LOSSY 1=RELIABLE
    const body = { room, data: Buffer.from(data).toString('base64'), kind: reliable ? 1 : 0, topic: this.topic || 'picktv.watchparty.v1' };
    const r = await this._request('/twirp/livekit.RoomService/SendData', body, token);
    return r.status === 200;
  }
  async setCanPublish(room, identity, allowed) {
    if (!this.enabled) return true;
    const token = this.serverToken({ roomAdmin: true });
    const body = { room, identity, permission: { canSubscribe: true, canPublish: allowed, canPublishData: false, canPublishSources: ['microphone'] } };
    const r = await this._request('/twirp/livekit.RoomService/UpdateParticipant', body, token);
    return r.status === 200;
  }
  async kick(room, identity) {
    if (!this.enabled) return true;
    const token = this.serverToken({ roomAdmin: true });
    const r = await this._request('/twirp/livekit.RoomService/RemoveParticipant', { room, identity }, token);
    return r.status === 200;
  }
}

module.exports = { LiveKit };

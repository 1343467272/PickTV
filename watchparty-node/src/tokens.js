'use strict';
// 会话令牌：与 Go watchparty-server internal/session/token.go 字节级兼容的 HS256 JWT。
const crypto = require('crypto');

class ClaimsError extends Error {
  constructor(message) { super(message); this.name = 'ClaimsError'; }
}

function b64url(data) {
  return Buffer.from(data).toString('base64url');
}

class Signer {
  constructor(secret) { this.secret = Buffer.from(String(secret)); }

  sign(claims) {
    const header = Buffer.from(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
    const payload = Buffer.from(JSON.stringify(claims));
    const unsigned = b64url(header) + '.' + b64url(payload);
    return unsigned + '.' + b64url(this.mac(unsigned));
  }

  mac(text) {
    return crypto.createHmac('sha256', this.secret).update(text).digest();
  }

  verify(token, nowMs = Date.now()) {
    const parts = String(token).split('.');
    if (parts.length !== 3) throw new ClaimsError('invalid or expired session');
    const expected = b64url(this.mac(parts[0] + '.' + parts[1]));
    if (!crypto.timingSafeEqual(Buffer.from(parts[2]), Buffer.from(expected))) {
      throw new ClaimsError('invalid or expired session');
    }
    let claims;
    try {
      claims = JSON.parse(Buffer.from(parts[1], 'base64url').toString('utf8'));
    } catch (e) {
      throw new ClaimsError('invalid or expired session');
    }
    if (typeof claims.exp !== 'number' || claims.exp <= Math.floor(nowMs / 1000) ||
        !claims.room || !claims.participant) {
      throw new ClaimsError('invalid or expired session');
    }
    return claims;
  }
}

module.exports = { Signer, ClaimsError, b64url };

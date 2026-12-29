'use strict';
const { test } = require('node:test');
const assert = require('node:assert');
const { Signer } = require('../src/tokens');

test('token sign/verify roundtrip', () => {
  const s = new Signer('a-very-long-secret-key-0123456789abcdef');
  const token = s.sign({ room: 'ABC123', participant: 'p_x', device: 'd12345678', exp: Math.floor(Date.now() / 1000) + 3600 });
  const claims = s.verify(token);
  assert.equal(claims.room, 'ABC123');
  assert.equal(claims.participant, 'p_x');
  assert.equal(claims.device, 'd12345678');
});

test('token tampering rejected', () => {
  const s = new Signer('a-very-long-secret-key-0123456789abcdef');
  const token = s.sign({ room: 'ABC123', participant: 'p_x', device: 'd12345678', exp: Math.floor(Date.now() / 1000) + 3600 });
  const parts = token.split('.');
  const forged = Buffer.from(JSON.stringify({ room: 'ZZZ999', participant: 'p_y', device: 'd12345678', exp: Math.floor(Date.now() / 1000) + 3600 })).toString('base64url');
  assert.throws(() => s.verify(parts[0] + '.' + forged + '.' + parts[2]), /invalid/);
});

test('expired token rejected', () => {
  const s = new Signer('a-very-long-secret-key-0123456789abcdef');
  const token = s.sign({ room: 'ABC123', participant: 'p_x', device: 'd12345678', exp: Math.floor(Date.now() / 1000) - 10 });
  assert.throws(() => s.verify(token), /invalid/);
});

test('different secret rejected', () => {
  const a = new Signer('secret-a-0123456789abcdef0123456789');
  const b = new Signer('secret-b-0123456789abcdef0123456789');
  const token = a.sign({ room: 'ABC123', participant: 'p_x', device: 'd12345678', exp: Math.floor(Date.now() / 1000) + 3600 });
  assert.throws(() => b.verify(token), /invalid/);
});

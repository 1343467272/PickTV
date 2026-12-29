'use strict';
// 低层 HTTP 客户端（agent:false + Connection: close），避免 undici keep-alive
// 阻止测试进程退出。
const http = require('http');

function request(method, url, body, token, timeoutMs = 8000) {
  return new Promise((resolve, reject) => {
    const u = new URL(url);
    const headers = { Connection: 'close' };
    if (body !== undefined && body !== null) headers['Content-Type'] = 'application/json';
    if (token) headers['Authorization'] = 'Bearer ' + token;
    const data = body === undefined || body === null ? undefined : Buffer.from(JSON.stringify(body));
    if (data) headers['Content-Length'] = data.length;
    const req = http.request({
      hostname: u.hostname, port: u.port, path: u.pathname + u.search, method,
      headers, agent: false,
    }, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => resolve({ status: res.statusCode, text: Buffer.concat(chunks).toString('utf8') }));
    });
    req.setTimeout(timeoutMs, () => req.destroy(new Error('request timeout')));
    req.on('error', reject);
    if (data) req.write(data);
    req.end();
  });
}

async function api(baseUrl, method, urlPath, body, token) {
  const r = await request(method, baseUrl + urlPath, body, token);
  let data = null;
  try { data = r.text ? JSON.parse(r.text) : null; } catch (e) { data = null; }
  return { status: r.status, data, text: r.text };
}

module.exports = { request, api };

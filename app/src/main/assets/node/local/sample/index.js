'use strict';

/*
 * PickTV local Node service sample.
 *
 * A tiny HTTP service used to verify the local Node runtime without needing an
 * external project. It is served from http://127.0.0.1:<port>/ after start.
 */

const http = require('http');

const page = '<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">'
  + '<meta name="viewport" content="width=device-width,initial-scale=1">'
  + '<title>PickTV 本地 Node 服务</title>'
  + '<style>body{font-family:sans-serif;background:#111;color:#eee;padding:24px}'
  + 'code{background:#222;padding:2px 6px;border-radius:4px}</style></head><body>'
  + '<h1>PickTV 本地 Node 服务</h1>'
  + '<p>示例服务运行正常。</p>'
  + '<p>Node 版本：<code>' + process.version + '</code></p>'
  + '<p>当前时间：<code>' + new Date().toISOString() + '</code></p>'
  + '</body></html>';

let server = null;

function startServer(config) {
  return new Promise(function (resolve, reject) {
    server = http.createServer(function (request, response) {
      if (request.url === '/health' || request.url === '/healthz') {
        const body = JSON.stringify({ ok: true, name: 'picktv-node-sample' });
        response.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
        response.end(body);
        return;
      }
      response.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
      response.end(page);
    });
    server.once('error', reject);
    const port = Number(process.env.PORT) > 0 ? Number(process.env.PORT) : 0;
    server.listen(port, process.env.HOST || '127.0.0.1', resolve);
  });
}

module.exports.start = async function start(config) {
  await startServer(config);
  console.log('picktv-node-sample ready on ' + server.address().port);
};

module.exports.stop = function stop() {
  return new Promise(function (resolve) {
    if (!server) { resolve(); return; }
    server.close(function () { resolve(); });
  });
};

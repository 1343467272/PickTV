'use strict';

const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const net = require('net');
const crypto = require('crypto');
const { spawn, execFileSync } = require('child_process');

const FIXTURE_DIR = path.join(__dirname, 'fixtures', 'fake-source');
const REPO_ROOT = path.resolve(__dirname, '..', '..');

function makeTempDir(prefix = 'picktv-webui-test-') {
  return fs.mkdtempSync(path.join(os.tmpdir(), prefix));
}

function freePort() {
  return new Promise((resolve, reject) => {
    const server = net.createServer();
    server.on('error', reject);
    server.listen(0, '127.0.0.1', () => {
      const port = server.address().port;
      server.close(() => resolve(port));
    });
  });
}

function md5(buffer) {
  return crypto.createHash('md5').update(buffer).digest('hex');
}

function startManifestServer({ mediaDir } = {}) {
  let content = fs.readFileSync(path.join(FIXTURE_DIR, 'index.js'));
  const mediaRoutes = new Map(); // pathname -> file path
  const server = http.createServer((req, res) => {
    const url = new URL(req.url, 'http://localhost');
    const pathname = url.pathname;
    if (pathname === '/cat/index.js.md5') {
      const body = md5(content);
      res.writeHead(200, { 'Content-Type': 'application/octet-stream', 'Content-Length': body.length });
      res.end(body);
      return;
    }
    if (pathname === '/cat/index.js') {
      res.writeHead(200, { 'Content-Type': 'text/javascript; charset=utf-8', 'Content-Length': content.length });
      res.end(content);
      return;
    }
    if (pathname === '/sub.srt') {
      const body = '1\n00:00:00,000 --> 00:00:05,000\n测试字幕\n';
      res.writeHead(200, { 'Content-Type': 'application/x-subrip; charset=utf-8', 'Content-Length': Buffer.byteLength(body) });
      res.end(body);
      return;
    }
    if (mediaRoutes.has(pathname)) {
      const file = mediaRoutes.get(pathname);
      let stat;
      try { stat = fs.statSync(file); } catch (e) {
        res.writeHead(404); res.end('missing'); return;
      }
      const range = req.headers.range;
      if (range) {
        const m = /bytes=(\d*)-(\d*)/.exec(range);
        if (m) {
          const start = m[1] ? Number(m[1]) : 0;
          const end = m[2] ? Math.min(Number(m[2]), stat.size - 1) : stat.size - 1;
          if (start <= end && start < stat.size) {
            res.writeHead(206, {
              'Content-Type': 'video/mp4', 'Accept-Ranges': 'bytes',
              'Content-Range': `bytes ${start}-${end}/${stat.size}`,
              'Content-Length': end - start + 1,
            });
            fs.createReadStream(file, { start, end }).pipe(res);
            return;
          }
        }
      }
      res.writeHead(200, { 'Content-Type': 'video/mp4', 'Accept-Ranges': 'bytes', 'Content-Length': stat.size });
      fs.createReadStream(file).pipe(res);
      return;
    }
    res.writeHead(404, { 'Content-Type': 'text/plain' });
    res.end('not found');
  });
  return new Promise((resolve, reject) => {
    server.on('error', reject);
    server.listen(0, '0.0.0.0', () => {
      const port = server.address().port;
      resolve({
        port,
        mediaBase: `http://127.0.0.2:${port}`,
        url: `http://127.0.0.1:${port}/cat/index.js.md5`,
        scriptUrl: `http://127.0.0.1:${port}/cat/index.js`,
        setContent(text) { content = Buffer.from(text); },
        restoreContent() { content = fs.readFileSync(path.join(FIXTURE_DIR, 'index.js')); },
        serveMedia(route, file) { mediaRoutes.set(route, file); },
        close() { return new Promise((done) => { try { server.close(() => done()); } catch (e) { done(); } setTimeout(done, 300).unref(); }); },
      });
    });
  });
}

let cachedMediaDir = '';
function ensureSampleVideos() {
  if (cachedMediaDir && fs.existsSync(path.join(cachedMediaDir, 'sample10-long.mp4'))) return cachedMediaDir;
  const dir = path.join(os.tmpdir(), 'picktv-webui-test-media');
  fs.mkdirSync(dir, { recursive: true });
  const long = path.join(dir, 'sample10-long.mp4');
  const short = path.join(dir, 'short10.mp4');
  const make = (duration, file) => {
    if (fs.existsSync(file) && fs.statSync(file).size > 1000) return;
    execFileSync('ffmpeg', [
      '-hide_banner', '-loglevel', 'error', '-y',
      '-f', 'lavfi', '-i', `testsrc2=size=320x240:rate=24:duration=${duration}`,
      '-pix_fmt', 'yuv420p10le', '-c:v', 'libx265', '-x265-params', 'log-level=error',
      '-tag:v', 'hvc1', '-an', file,
    ], { stdio: 'pipe' });
  };
  make(22, long);
  make(1.2, short);
  cachedMediaDir = dir;
  return dir;
}

function writeFixtureConfig(dataDir, sourceId, config) {
  const dir = path.join(dataDir, 'sources', sourceId, 'data');
  fs.mkdirSync(dir, { recursive: true });
  fs.writeFileSync(path.join(dir, 'fixture-config.json'), JSON.stringify(config || {}));
}

/** Write a fixture config for the first source in a data dir. */
function writeSourceFixtureConfig(dataDir, config) {
  const sources = fs.readdirSync(path.join(dataDir, 'sources'));
  if (!sources.length) throw new Error('no source dir yet');
  writeFixtureConfig(dataDir, sources[0], config);
}

async function waitFor(fn, { timeout = 10000, interval = 100, label = 'condition' } = {}) {
  const deadline = Date.now() + timeout;
  let lastError = null;
  while (Date.now() < deadline) {
    try {
      const value = await fn();
      if (value) return value;
    } catch (error) {
      lastError = error;
    }
    await new Promise((resolve) => setTimeout(resolve, interval));
  }
  throw new Error(`waitFor timeout (${label})` + (lastError ? `: ${lastError.message}` : ''));
}

async function startWatchpartyServer({ dataDir } = {}) {
  const script = path.join(REPO_ROOT, 'watchparty-node', 'index.js');
  if (!fs.existsSync(script)) throw new Error('watchparty-node not found at ' + script);
  const dir = dataDir || makeTempDir('picktv-wp-');
  const port = await freePort();
  const child = spawn(process.execPath, [script, 'serve'], {
    env: Object.assign({}, process.env, {
      LISTEN_ADDR: `127.0.0.1:${port}`,
      PUBLIC_URL: `http://127.0.0.1:${port}`,
      DATA_DIR: dir,
      CREATE_KEY: 'testkey',
      LIVEKIT_URL: '',
      LIVEKIT_API_URL: '',
      LIVEKIT_API_KEY: '',
      LIVEKIT_API_SECRET: '',
    }),
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  let log = '';
  child.stdout.on('data', (d) => { log += d.toString(); });
  child.stderr.on('data', (d) => { log += d.toString(); });
  const serverUrl = `http://127.0.0.1:${port}`;
  await waitFor(async () => {
    const res = await fetch(serverUrl + '/healthz');
    return res.ok;
  }, { timeout: 8000, label: 'watchparty server start' }).catch((error) => {
    throw new Error(error.message + '\n' + log);
  });
  return {
    port,
    serverUrl,
    dataDir: dir,
    getLog: () => log,
    async stop() {
      try { child.kill('SIGTERM'); } catch (e) { /* ignore */ }
      await new Promise((resolve) => {
        const timer = setTimeout(() => { try { child.kill('SIGKILL'); } catch (e) { /* ignore */ } resolve(); }, 2000);
        child.once('exit', () => { clearTimeout(timer); resolve(); });
      });
    },
  };
}

module.exports = {
  FIXTURE_DIR,
  REPO_ROOT,
  makeTempDir,
  freePort,
  md5,
  startManifestServer,
  ensureSampleVideos,
  writeFixtureConfig,
  writeSourceFixtureConfig,
  waitFor,
  startWatchpartyServer,
};

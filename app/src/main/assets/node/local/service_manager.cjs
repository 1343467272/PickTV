'use strict';

/*
 * PickTV local Node service manager.
 *
 * Ported from the embedded Node.js runtime of the PeekPro Android client
 * (assets/nodejs/service_manager.cjs). It is started by the Android app as the
 * embedded Node main script and exposes a loopback-only control API:
 *
 *   POST /start    { id, scriptPath, workingDir, env } -> { success, id, port }
 *   POST /stop     { id }                              -> { success, id }
 *   GET  /list                                         -> { success, services }
 *   GET  /health                                       -> { success, ... }
 *   POST /shutdown                                     -> { success }
 *
 * Every managed project runs inside a worker_threads.Worker so one runaway or
 * crashing service cannot take the control server (or the other services)
 * down. The chosen control port is published in service_manager_port.txt next
 * to this file so the Android side can discover it after startup.
 */

const http = require('http');
const fs = require('fs');
const path = require('path');
const { Worker } = require('worker_threads');

const runtimeDir = __dirname;
const workerEntryPath = path.join(runtimeDir, 'worker_entry.cjs');
const controlPortFilePath = path.join(runtimeDir, 'service_manager_port.txt');
const startTimeoutMs = Number(process.env.PICKTV_SERVICE_START_TIMEOUT_MS) > 0
  ? Number(process.env.PICKTV_SERVICE_START_TIMEOUT_MS)
  : 20000;

const services = new Map();
let shuttingDown = false;

function log() {
  const args = Array.prototype.slice.call(arguments);
  console.log('[ServiceManager] ' + args.join(' '));
}

function sendJson(res, statusCode, payload) {
  const body = JSON.stringify(payload);
  res.writeHead(statusCode, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
  });
  res.end(body);
}

function readBody(req) {
  return new Promise(function (resolve, reject) {
    const chunks = [];
    req.on('data', function (chunk) { chunks.push(chunk); });
    req.on('end', function () {
      const text = Buffer.concat(chunks).toString('utf8');
      if (!text) { resolve({}); return; }
      try { resolve(JSON.parse(text)); } catch (error) { reject(error); }
    });
    req.on('error', reject);
  });
}

async function handleStart(req, res) {
  let body;
  try {
    body = await readBody(req);
  } catch (error) {
    sendJson(res, 400, { success: false, error: 'Invalid JSON body' });
    return;
  }
  const id = body && body.id;
  const scriptPath = body && body.scriptPath;
  const workingDir = body && body.workingDir;
  const env = (body && body.env) || {};
  if (!id || !scriptPath || !workingDir) {
    sendJson(res, 400, { success: false, error: 'Missing id, scriptPath, or workingDir' });
    return;
  }
  const existing = services.get(id);
  if (existing && existing.status !== 'stopped') {
    log('restarting service', id);
    try {
      await terminateWorker(id);
    } catch (error) {
      log('failed to stop existing service', id, error && error.message);
    }
  }
  log('starting service', id, 'script', scriptPath, 'dir', workingDir);
  try {
    const port = await startWorker(id, scriptPath, workingDir, env);
    sendJson(res, 200, { success: true, id: id, port: port });
  } catch (error) {
    sendJson(res, 500, {
      success: false,
      error: error && error.message ? error.message : String(error),
    });
  }
}

async function handleStop(req, res) {
  let body;
  try {
    body = await readBody(req);
  } catch (error) {
    sendJson(res, 400, { success: false, error: 'Invalid JSON body' });
    return;
  }
  const id = body && body.id;
  if (!id) {
    sendJson(res, 400, { success: false, error: 'Missing id' });
    return;
  }
  if (!services.has(id)) {
    sendJson(res, 404, { success: false, error: 'Service not found: ' + id });
    return;
  }
  log('stopping service', id);
  try {
    await terminateWorker(id);
    sendJson(res, 200, { success: true, id: id });
  } catch (error) {
    sendJson(res, 500, {
      success: false,
      error: error && error.message ? error.message : String(error),
    });
  }
}

function handleList(req, res) {
  const list = [];
  services.forEach(function (service, id) {
    list.push({
      id: id,
      port: service.port,
      status: service.status,
      workingDir: service.workingDir,
      scriptPath: service.scriptPath,
    });
  });
  sendJson(res, 200, { success: true, services: list });
}

function handleHealth(req, res) {
  sendJson(res, 200, {
    success: true,
    name: 'picktv-node-service-manager',
    uptime: process.uptime(),
    nodeVersion: process.version,
    serviceCount: services.size,
  });
}

const controlServer = http.createServer(function (req, res) {
  const url = req.url || '/';
  const method = req.method || 'GET';
  try {
    if (method === 'POST' && url === '/start') { handleStart(req, res); return; }
    if (method === 'POST' && url === '/stop') { handleStop(req, res); return; }
    if (method === 'GET' && url === '/list') { handleList(req, res); return; }
    if (method === 'GET' && url === '/health') { handleHealth(req, res); return; }
    if (method === 'POST' && url === '/shutdown') {
      sendJson(res, 200, { success: true });
      shutdown('http');
      return;
    }
    sendJson(res, 404, { success: false, error: 'Not found' });
  } catch (error) {
    log('unhandled error', error && error.stack ? error.stack : error);
    sendJson(res, 500, {
      success: false,
      error: error && error.message ? error.message : String(error),
    });
  }
});

controlServer.on('error', function (error) {
  log('control server error', error && error.message ? error.message : error);
});

controlServer.listen(0, '127.0.0.1', function () {
  const controlPort = controlServer.address().port;
  log('control server listening on port', controlPort);
  try {
    fs.writeFileSync(controlPortFilePath, String(controlPort), 'utf8');
  } catch (error) {
    log('failed to write control port file', error && error.message);
  }
});

function startWorker(id, scriptPath, workingDir, env) {
  return new Promise(function (resolve, reject) {
    const service = {
      worker: null,
      port: 0,
      status: 'starting',
      workingDir: workingDir,
      scriptPath: scriptPath,
    };
    services.set(id, service);

    let settled = false;
    const timer = setTimeout(function () {
      if (settled) { return; }
      settled = true;
      service.status = 'running';
      resolve(service.port || 0);
    }, startTimeoutMs);

    function settlePort(port) {
      if (settled) { return; }
      settled = true;
      clearTimeout(timer);
      resolve(port);
    }

    let worker;
    try {
      worker = new Worker(workerEntryPath, {
        workerData: {
          id: id,
          scriptPath: scriptPath,
          workingDir: workingDir,
          env: env,
        },
      });
    } catch (error) {
      settled = true;
      clearTimeout(timer);
      services.delete(id);
      reject(error);
      return;
    }
    service.worker = worker;

    worker.on('message', function (message) {
      if (!message) { return; }
      if (message.type === 'port' && typeof message.port === 'number') {
        service.port = message.port;
        service.status = 'running';
        log('service', id, 'listening on port', message.port);
        settlePort(message.port);
      } else if (message.type === 'error') {
        service.status = 'error';
        service.error = message.message || 'error';
        log('service', id, 'error', message.message);
      } else if (message.type === 'log') {
        log('[' + id + ']', message.message);
      }
    });

    worker.on('error', function (error) {
      service.status = 'error';
      service.error = error && error.message ? error.message : String(error);
      log('worker error for', id, service.error);
      if (!settled) {
        settled = true;
        clearTimeout(timer);
        services.delete(id);
        reject(error);
      }
    });

    worker.on('exit', function (code) {
      log('worker', id, 'exited with code', code);
      service.status = 'stopped';
      service.worker = null;
      if (!settled) {
        settled = true;
        clearTimeout(timer);
        services.delete(id);
        reject(new Error('Worker exited with code ' + code));
      }
    });
  });
}

function terminateWorker(id) {
  return new Promise(function (resolve) {
    const service = services.get(id);
    if (!service || !service.worker) {
      services.delete(id);
      resolve();
      return;
    }
    const worker = service.worker;
    service.status = 'stopping';
    const forceTimer = setTimeout(function () {
      log('force terminating worker', id);
      worker.terminate().then(resolve).catch(resolve);
      services.delete(id);
    }, 5000);
    try {
      worker.postMessage({ type: 'shutdown' });
    } catch (error) {
      /* ignore */
    }
    worker.once('exit', function () {
      clearTimeout(forceTimer);
      services.delete(id);
      resolve();
    });
  });
}

function shutdown(reason) {
  if (shuttingDown) { return; }
  shuttingDown = true;
  log('shutting down (' + reason + ')');
  const ids = Array.from(services.keys());
  let pending = ids.length;
  function done() {
    pending -= 1;
    if (pending > 0) { return; }
    try { controlServer.close(); } catch (error) { /* ignore */ }
    try { fs.unlinkSync(controlPortFilePath); } catch (error) { /* ignore */ }
    process.exit(0);
  }
  if (pending === 0) { done(); return; }
  ids.forEach(function (id) {
    terminateWorker(id).then(done).catch(done);
  });
}

try {
  process.on('SIGTERM', function () { shutdown('SIGTERM'); });
  process.on('SIGINT', function () { shutdown('SIGINT'); });
} catch (error) {
  /* nodejs-mobile may not support process signal listeners */
}

process.on('uncaughtException', function (error) {
  log('uncaught exception', error && error.stack ? error.stack : error);
});

process.on('unhandledRejection', function (reason) {
  log('unhandled rejection', reason);
});

log('service manager started, pid', process.pid, process.version, process.platform, process.arch);
log('worker entry', workerEntryPath);

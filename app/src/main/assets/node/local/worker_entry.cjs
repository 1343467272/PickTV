'use strict';

/*
 * PickTV local Node service worker.
 *
 * Ported from the embedded Node.js runtime of the PeekPro Android client
 * (assets/nodejs/worker_entry.cjs). One worker runs one local Node project:
 *
 *  - it chdirs into the project directory and applies the project env;
 *  - it patches net.Server.prototype.listen to discover the real listening
 *    port and reports it back to the service manager;
 *  - it writes server_port.txt / server_ports.json for clients that poll the
 *    filesystem instead;
 *  - it records console output in service.log and lines produced through
 *    messageToDart(...) in message_queue.jsonl;
 *  - it fails loudly by writing startup_error.log when the project cannot
 *    start.
 */

const { parentPort, workerData } = require('worker_threads');
const path = require('path');
const fs = require('fs');
const http = require('http');
const net = require('net');
const https = require('https');
const { pathToFileURL } = require('url');

const data = workerData || {};
const id = data.id || 'service';
const scriptPath = data.scriptPath;
const workingDir = data.workingDir || process.cwd();
const env = data.env || {};

function sendToParent(message) {
  try {
    if (parentPort) { parentPort.postMessage(message); }
  } catch (error) {
    /* ignore */
  }
}

const logFilePath = path.join(workingDir, 'service.log');
const portFilePath = path.join(workingDir, 'server_port.txt');
const portsFilePath = path.join(workingDir, 'server_ports.json');
const messageQueuePath = path.join(workingDir, 'message_queue.jsonl');
const serverConfigPath = path.join(workingDir, 'server_config.json');
const startupErrorPath = path.join(workingDir, 'startup_error.log');

let logFileReady = false;

function appendLogLine(line) {
  const text = String(line);
  try {
    if (!logFileReady) {
      logFileReady = true;
      try {
        const stat = fs.statSync(logFilePath);
        if (stat.size > 512 * 1024) { fs.truncateSync(logFilePath, 0); }
      } catch (error) { /* file does not exist yet */ }
    }
    fs.appendFileSync(logFilePath, text + '\n', 'utf8');
  } catch (error) {
    /* ignore */
  }
}

function log(message) {
  const text = '[Worker:' + id + '] ' + message;
  console.log(text);
  appendLogLine(text);
}

function appendQueueLine(line) {
  try {
    fs.appendFileSync(messageQueuePath, String(line) + '\n', 'utf8');
  } catch (error) {
    /* ignore */
  }
}

function emitMessageToDart(action, opt) {
  try {
    appendQueueLine(JSON.stringify({ action: action, opt: opt }));
  } catch (error) {
    /* ignore */
  }
}

if (env && typeof env === 'object') {
  Object.keys(env).forEach(function (key) {
    if (env[key] === undefined || env[key] === null) { return; }
    process.env[key] = String(env[key]);
  });
}

const dartMessagePort = Number.parseInt(process.env.PICKTV_DART_MESSAGE_PORT || '0', 10);
if (Number.isInteger(dartMessagePort) && dartMessagePort > 0) {
  try {
    Object.defineProperty(globalThis, 'catDartServerPort', {
      configurable: false,
      enumerable: false,
      get: function () { return dartMessagePort; },
      set: function () { /* ignore */ },
    });
    log('Injected catDartServerPort: ' + dartMessagePort);
  } catch (error) {
    globalThis.catDartServerPort = function () { return dartMessagePort; };
  }
}

try {
  process.chdir(workingDir);
} catch (error) {
  // worker_threads forbids process.chdir(), so map the working directory for
  // projects that rely on process.cwd().
  try {
    process.cwd = function mappedCwd() { return workingDir; };
  } catch (mapError) {
    /* ignore */
  }
  log('Working directory mapped: ' + workingDir);
}

try {
  if (fs.existsSync(portFilePath)) { fs.unlinkSync(portFilePath); }
  if (fs.existsSync(portsFilePath)) { fs.unlinkSync(portsFilePath); }
  if (fs.existsSync(startupErrorPath)) { fs.unlinkSync(startupErrorPath); }
} catch (error) {
  /* ignore */
}

function writeStartupError(error) {
  try {
    const message = error && error.message ? error.message : String(error);
    const stack = error && error.stack ? error.stack : '';
    fs.writeFileSync(startupErrorPath, message + '\n' + stack, 'utf8');
  } catch (writeError) {
    /* ignore */
  }
}

let redirectServerBaseUrl = null;
let redirectServerAuth = null;
try {
  if (fs.existsSync(serverConfigPath)) {
    const serverConfig = JSON.parse(fs.readFileSync(serverConfigPath, 'utf8'));
    if (serverConfig.url) {
      redirectServerBaseUrl = serverConfig.url;
      redirectServerAuth = serverConfig.authorization || null;
    }
  }
} catch (error) {
  /* ignore */
}

(function interceptConsoleLog() {
  const originalLog = console.log;
  console.log = function patchedConsoleLog() {
    const args = Array.prototype.slice.call(arguments);
    originalLog.apply(console, args);
    try {
      const message = args.map(function (value) {
        if (value == null) { return ''; }
        if (typeof value === 'string') { return value; }
        if (Buffer.isBuffer(value)) { return '[binary ' + value.length + ' bytes]'; }
        try { return JSON.stringify(value); } catch (error) { return String(value); }
      }).join(' ');
      const match = message.match(/messageToDart\s+([\s\S]+)/);
      if (match) { appendQueueLine(match[1].trim()); }
    } catch (error) {
      /* ignore */
    }
  };
})();

let portReported = false;
const observedPorts = new Set();
let portFilePollTimer = null;

function recordObservedPort(port) {
  if (!Number.isInteger(port) || port <= 0) { return; }
  observedPorts.add(port);
  try {
    fs.writeFileSync(
      portsFilePath,
      JSON.stringify({ ports: Array.from(observedPorts).sort(function (a, b) { return a - b; }) }),
      'utf8',
    );
  } catch (error) {
    /* ignore */
  }
}

function finalizePort(port, source) {
  if (!port || typeof port !== 'number' || port <= 0 || portReported) { return; }
  recordObservedPort(port);
  portReported = true;
  if (portFilePollTimer) { clearInterval(portFilePollTimer); portFilePollTimer = null; }
  log('Service listening on port ' + port + ' (' + source + ')');
  sendToParent({ type: 'port', port: port });
  try { fs.writeFileSync(portFilePath, String(port), 'utf8'); } catch (error) { /* ignore */ }
}

function tryReportPortFromFile(source) {
  if (portReported) { return false; }
  try {
    if (!fs.existsSync(portFilePath)) { return false; }
    const content = fs.readFileSync(portFilePath, 'utf8').trim();
    const port = Number(content);
    if (Number.isInteger(port) && port > 0) {
      finalizePort(port, source);
      return true;
    }
  } catch (error) {
    /* ignore */
  }
  return false;
}

const originalListen = net.Server.prototype.listen;
net.Server.prototype.listen = function patchedListen() {
  const args = Array.prototype.slice.call(arguments);
  const result = originalListen.apply(this, args);
  this.once('error', function (error) {
    if (portReported) { return; }
    log('Listen failed: ' + (error && error.message ? error.message : error));
    writeStartupError(error);
    sendToParent({
      type: 'error',
      message: error && error.message ? error.message : String(error),
    });
  });
  this.on('listening', function () {
    const address = this.address();
    if (!address || typeof address.port !== 'number') { return; }
    recordObservedPort(address.port);
    finalizePort(address.port, 'listen');
  });
  return result;
};

portFilePollTimer = setInterval(function () {
  tryReportPortFromFile('port-file');
}, 500);

if (parentPort) {
  parentPort.on('message', function (message) {
    if (message && message.type === 'shutdown') {
      log('Received shutdown signal');
      setTimeout(function () { process.exit(0); }, 300);
    }
  });
}

process.on('uncaughtException', function (error) {
  if (error && error.code === 'ERR_HTTP_HEADERS_SENT') { return; }
  log('Uncaught exception: ' + (error && error.message ? error.message : error));
  appendLogLine(error && error.stack ? error.stack : '');
  writeStartupError(error);
  sendToParent({ type: 'error', message: error && error.message ? error.message : String(error) });
  if (!portReported) { process.exit(1); }
});

process.on('unhandledRejection', function (reason) {
  const message = reason instanceof Error ? reason.message : String(reason);
  log('Unhandled rejection: ' + message);
  appendLogLine(reason instanceof Error && reason.stack ? reason.stack : '');
  writeStartupError(reason);
  sendToParent({ type: 'error', message: message });
  if (!portReported) { process.exit(1); }
});

// nodejs-mobile cannot register OS signal listeners; keep projects that
// register SIGINT/SIGTERM handlers loadable. Shutdown is driven by the
// parentPort message instead.
['on', 'once', 'addListener', 'prependListener', 'prependOnceListener'].forEach(function (methodName) {
  const originalMethod = process[methodName];
  if (typeof originalMethod !== 'function') { return; }
  process[methodName] = function patchedProcessListener(event) {
    if (event === 'SIGINT' || event === 'SIGTERM') { return process; }
    return originalMethod.apply(process, arguments);
  };
});

function normalizeHeaders(headers) {
  if (!headers) { return {}; }
  const result = {};
  Object.keys(headers).forEach(function (key) {
    const value = headers[key];
    if (value == null) { return; }
    result[key] = Array.isArray(value) ? value.join(', ') : String(value);
  });
  return result;
}

function shouldRedirectToServer(options) {
  const host = String((options && (options.host || options.hostname)) || '');
  return !!redirectServerBaseUrl && (host === '' || host === 'localhost' || host === '127.0.0.1');
}

function applyServerRedirect(options) {
  if (!redirectServerBaseUrl || !options || typeof options !== 'object') { return options; }
  try {
    const serverUrl = new URL(redirectServerBaseUrl);
    options.protocol = serverUrl.protocol;
    options.hostname = serverUrl.hostname;
    options.host = serverUrl.host;
    options.port = serverUrl.port || (serverUrl.protocol === 'https:' ? 443 : 80);
    options.headers = options.headers || {};
    options.headers.Host = serverUrl.host;
    if (redirectServerAuth) { options.headers.Authorization = redirectServerAuth; }
  } catch (error) {
    /* ignore */
  }
  return options;
}

function rewriteRequestArgs(args) {
  const rewritten = Array.prototype.slice.call(args);
  const input = rewritten[0];
  if (typeof input === 'string' || input instanceof URL) {
    return rewritten;
  }
  if (input && typeof input === 'object' && shouldRedirectToServer(input)) {
    rewritten[0] = applyServerRedirect(Object.assign({}, input));
  }
  return rewritten;
}

const originalHttpRequest = http.request;
const originalHttpsRequest = https.request;

http.request = function patchedHttpRequest() {
  const args = rewriteRequestArgs(arguments);
  const input = args[0];
  const protocol = input && typeof input === 'object' ? String(input.protocol || 'http:') : 'http:';
  if (protocol === 'https:') { return originalHttpsRequest.apply(https, args); }
  return originalHttpRequest.apply(http, args);
};

http.get = function patchedHttpGet() {
  const request = http.request.apply(http, arguments);
  request.end();
  return request;
};

https.request = function patchedHttpsRequest() {
  const args = rewriteRequestArgs(arguments);
  return originalHttpsRequest.apply(https, args);
};

https.get = function patchedHttpsGet() {
  const request = https.request.apply(https, arguments);
  request.end();
  return request;
};

const resolvedScript = path.resolve(workingDir, scriptPath);
log('Loading script: ' + resolvedScript);
appendLogLine('[' + new Date().toISOString() + '] starting ' + resolvedScript);

if (!fs.existsSync(resolvedScript)) {
  const message = 'Script not found: ' + resolvedScript;
  log(message);
  writeStartupError(new Error(message));
  sendToParent({ type: 'error', message: message });
  process.exit(1);
}

const extension = path.extname(resolvedScript).toLowerCase();

async function loadScript() {
  if (extension === '.mjs') {
    const module = await import(pathToFileURL(resolvedScript).href);
    log('ESM module loaded: ' + Object.keys(module || {}).join(','));
    return;
  }
  try {
    require(resolvedScript);
    log('CJS module loaded successfully');
  } catch (error) {
    if (error && error.code === 'ERR_REQUIRE_ESM') {
      log('Script is ESM, using import()');
      const module = await import(pathToFileURL(resolvedScript).href);
      log('ESM module loaded: ' + Object.keys(module || {}).join(','));
      return;
    }
    throw error;
  }
}

loadScript().catch(function (error) {
  log('Failed to load script: ' + (error && error.message ? error.message : error));
  appendLogLine(error && error.stack ? error.stack : '');
  writeStartupError(error);
  sendToParent({ type: 'error', message: error && error.message ? error.message : String(error) });
  process.exit(1);
});

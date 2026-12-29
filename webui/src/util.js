'use strict';

const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

class AppError extends Error {
  constructor(message, status = 400, extra) {
    super(message);
    this.name = 'AppError';
    this.status = status;
    if (extra) this.extra = extra;
  }
}

class HttpRequestError extends Error {
  constructor(message, status, bodyText, json) {
    super(message);
    this.name = 'HttpRequestError';
    this.status = status;
    this.bodyText = bodyText || '';
    this.json = json || null;
  }
}

function sha256Hex(value) {
  return crypto.createHash('sha256').update(value).digest('hex');
}

function md5Hex(value) {
  return crypto.createHash('md5').update(value).digest('hex');
}

function randomHex(bytes = 16) {
  return crypto.randomBytes(bytes).toString('hex');
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function ensureDir(dir) {
  fs.mkdirSync(dir, { recursive: true });
}

/**
 * copyFileSync 的兼容版本：部分内核安全策略会拦截 copy_file_range /
 * FICLONE 系统调用（EPERM），此时退化为普通读写字节复制。
 */
function copyFileSafe(src, dest) {
  try {
    fs.copyFileSync(src, dest);
  } catch (e) {
    if (e.code !== 'EPERM' && e.code !== 'EOPNOTSUPP' && e.code !== 'ENOSYS') throw e;
    let mode;
    try { mode = fs.statSync(src).mode & 0o777; } catch (e2) { /* ignore */ }
    fs.writeFileSync(dest, fs.readFileSync(src), mode != null ? { mode } : undefined);
  }
}

function readJsonFile(file, fallback) {
  try {
    const text = fs.readFileSync(file, 'utf8');
    if (!text.trim()) return clone(fallback);
    return JSON.parse(text);
  } catch (e) {
    return clone(fallback);
  }
}

function writeJsonFile(file, value) {
  ensureDir(path.dirname(file));
  const text = JSON.stringify(value, null, 2);
  const tmp = `${file}.${process.pid}.${randomHex(4)}.tmp`;
  fs.writeFileSync(tmp, text, 'utf8');
  fs.renameSync(tmp, file);
}

function clone(value) {
  return value === undefined ? undefined : JSON.parse(JSON.stringify(value));
}

function nowMs() {
  return Date.now();
}

/**
 * Minimal shell-like argument splitter (single / double quotes, backslash escapes).
 * Used for user supplied extra mpv arguments (one per line or space separated).
 */
function parseShellArgs(input) {
  const text = String(input == null ? '' : input);
  const args = [];
  let current = '';
  let quote = '';
  let has = false;
  for (let i = 0; i < text.length; i++) {
    const ch = text[i];
    if (quote) {
      if (ch === quote) {
        quote = '';
      } else if (ch === '\\' && quote === '"' && i + 1 < text.length) {
        current += text[++i];
      } else {
        current += ch;
      }
      continue;
    }
    if (ch === '"' || ch === "'") {
      quote = ch;
      has = true;
      continue;
    }
    if (ch === '\n' || ch === '\r' || ch === '\t' || ch === ' ') {
      if (has || current.length) {
        args.push(current);
        current = '';
        has = false;
      }
      continue;
    }
    if (ch === '\\' && i + 1 < text.length) {
      current += text[++i];
      has = true;
      continue;
    }
    current += ch;
    has = true;
  }
  if (has || current.length) args.push(current);
  return args.filter((item, index) => {
    // Allow one argument per line; blank lines are ignored.
    return item !== '';
  });
}

function joinUrlPath(base, suffix) {
  const b = String(base || '').replace(/\/+$/, '');
  const s = String(suffix || '').replace(/^\/+/, '');
  return s ? `${b}/${s}` : b;
}

function truncate(text, max) {
  const value = String(text == null ? '' : text);
  if (value.length <= max) return value;
  return value.slice(0, Math.max(0, max - 1)) + '…';
}

/**
 * Thin wrapper around global fetch (Node 18+).
 * - Follows redirects by default.
 * - Applies an AbortController timeout.
 * - Supports a maximum response size for downloads.
 */
async function fetchBuffer(url, options = {}) {
  const {
    method = 'GET',
    headers = {},
    body = undefined,
    timeout = 30000,
    maxBytes = 0,
    redirect = 'follow',
    signal = undefined,
  } = options;
  const controller = new AbortController();
  let timedOut = false;
  const timer = setTimeout(() => { timedOut = true; controller.abort(); }, timeout);
  const onExternalAbort = () => controller.abort();
  if (signal) {
    if (signal.aborted) controller.abort();
    else signal.addEventListener('abort', onExternalAbort, { once: true });
  }
  const cleanup = () => {
    clearTimeout(timer);
    if (signal) {
      try { signal.removeEventListener('abort', onExternalAbort); } catch (e) { /* ignore */ }
    }
  };
  let response;
  try {
    response = await fetch(url, { method, headers, body, signal: controller.signal, redirect });
  } catch (error) {
    cleanup();
    let reason;
    if (controller.signal.aborted && !timedOut) reason = '请求已取消';
    else if (error && error.name === 'AbortError') reason = `请求超时（${Math.round(timeout / 1000)}s）`;
    else reason = (error && error.message) || '网络请求失败';
    const wrapped = new HttpRequestError(reason, 0, '', null);
    wrapped.aborted = !timedOut && controller.signal.aborted;
    throw wrapped;
  }
  try {
    const declared = Number(response.headers.get('content-length') || 0);
    if (maxBytes > 0 && declared > maxBytes) {
      throw new HttpRequestError('响应体超过大小限制', response.status, '', null);
    }
    const buffer = Buffer.from(await response.arrayBuffer());
    if (maxBytes > 0 && buffer.length > maxBytes) {
      throw new HttpRequestError('响应体超过大小限制', response.status, '', null);
    }
    return {
      status: response.status,
      ok: response.ok,
      headers: response.headers,
      buffer,
      text: buffer.toString('utf8'),
    };
  } catch (error) {
    if (error instanceof HttpRequestError) throw error;
    if (controller.signal.aborted) {
      const wrapped = new HttpRequestError(timedOut ? `请求超时（${Math.round(timeout / 1000)}s）` : '请求已取消', 0, '', null);
      wrapped.aborted = !timedOut;
      throw wrapped;
    }
    throw new HttpRequestError((error && error.message) || '网络请求失败', 0, '', null);
  } finally {
    cleanup();
  }
}

/**
 * JSON request helper. Throws HttpRequestError with a readable message on HTTP failure.
 */
async function requestJson(url, options = {}) {
  const {
    method = 'GET',
    body = undefined,
    headers = {},
    timeout = 30000,
    maxBytes = 8 * 1024 * 1024,
    signal = undefined,
  } = options;
  const requestHeaders = Object.assign({}, headers);
  let payload = body;
  if (body !== undefined && body !== null && typeof body !== 'string' && !Buffer.isBuffer(body)) {
    payload = JSON.stringify(body);
    if (!Object.keys(requestHeaders).some((key) => key.toLowerCase() === 'content-type')) {
      requestHeaders['Content-Type'] = 'application/json';
    }
  }
  const result = await fetchBuffer(url, { method, headers: requestHeaders, body: payload, timeout, maxBytes, signal });
  let json = null;
  if (result.text) {
    try {
      json = JSON.parse(result.text);
    } catch (e) {
      json = null;
    }
  }
  if (!result.ok) {
    let message = '';
    if (json && typeof json === 'object') {
      if (typeof json.message === 'string' && json.message) message = json.message;
      else if (json.error && typeof json.error === 'object' && typeof json.error.message === 'string') message = json.error.message;
      else if (typeof json.error === 'string') message = json.error;
      else if (typeof json.msg === 'string') message = json.msg;
    }
    if (!message) message = truncate(result.text.replace(/\s+/g, ' ').trim(), 300);
    throw new HttpRequestError(message || `HTTP ${result.status}`, result.status, truncate(result.text, 2000), json);
  }
  return json;
}

function errorMessage(error) {
  if (!error) return '未知错误';
  if (typeof error === 'string') return error;
  return error.message || String(error);
}

module.exports = {
  AppError,
  HttpRequestError,
  sha256Hex,
  md5Hex,
  randomHex,
  sleep,
  ensureDir,
  copyFileSafe,
  readJsonFile,
  writeJsonFile,
  clone,
  nowMs,
  parseShellArgs,
  joinUrlPath,
  truncate,
  fetchBuffer,
  requestJson,
  errorMessage,
};

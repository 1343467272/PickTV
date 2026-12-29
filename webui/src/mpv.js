'use strict';

const fs = require('fs');
const os = require('os');
const net = require('net');
const path = require('path');
const { spawn } = require('child_process');
const { EventEmitter } = require('events');
const { parseShellArgs, randomHex, sleep } = require('./util');

class MpvError extends Error {
  constructor(message) {
    super(message);
    this.name = 'MpvError';
  }
}

/**
 * Build the mpv command line for the persistent player session.
 * Key Linux 10-bit related switches are exposed through settings; everything else is left to mpv defaults.
 */
function buildMpvArgs(mpvSettings, socketPath) {
  const settings = mpvSettings || {};
  const args = [
    '--no-config',
    '--no-terminal',
    '--idle=yes',
    '--input-ipc-server=' + socketPath,
    '--osc=yes',
    '--osd-level=1',
    '--save-position-on-quit=no',
    '--keep-open=no',
    '--volume=100',
    '--volume-max=200',
    '--msg-level=all=warn',
    // 外挂字幕与弹幕同时存在时，mpv 会把弹幕放进副字幕轨；副字幕默认
    // secondary-sub-ass-override=strip 会剥掉 ASS 颜色/字号/移动标签，
    // 导致弹幕失去原始样式。保持 no，让副字幕也按 ASS 原始样式渲染。
    '--secondary-sub-ass-override=no',
  ];
  if (settings.hwdec) args.push('--hwdec=' + settings.hwdec);
  if (settings.vo && settings.vo !== 'auto') args.push('--vo=' + settings.vo);
  if (settings.gpuApi && settings.gpuApi !== 'auto') args.push('--gpu-api=' + settings.gpuApi);
  if (settings.toneMapping && settings.toneMapping !== 'auto') args.push('--tone-mapping=' + settings.toneMapping);
  if (settings.extraArgs) args.push(...parseShellArgs(settings.extraArgs));
  return args;
}

function cleanMpvEnv() {
  const env = Object.assign({}, process.env);
  // mpv reads proxy settings from the environment at startup; strip them so local loopback
  // proxies (node source streams) and direct playback don't get sent through the system proxy.
  // Users who need a proxy can pass --http-proxy=... via extraArgs in settings.
  for (const key of ['HTTP_PROXY', 'HTTPS_PROXY', 'ALL_PROXY', 'http_proxy', 'https_proxy', 'all_proxy', 'NO_PROXY', 'no_proxy']) {
    delete env[key];
  }
  return env;
}

function makeSocketPath(platform = process.platform) {
  if (platform === 'win32') {
    // Windows 上 mpv IPC 走命名管道（\\.\pipe\<name>），Node 的 net.connect 可直接连接。
    return `\\\\.\\pipe\\picktv-webui-${process.pid}-${randomHex(4)}`;
  }
  return path.join(os.tmpdir(), `picktv-webui-${process.pid}-${randomHex(4)}.sock`);
}

/** Minimal JSON-IPC client for a single mpv process. */
class MpvSession extends EventEmitter {
  constructor({ bin = 'mpv', args = [], socketPath }) {
    super();
    this.bin = bin;
    this.args = args;
    this.socketPath = socketPath;
    this.proc = null;
    this.socket = null;
    this.buffer = '';
    this.nextId = 1;
    this.pending = new Map();
    this.exited = false;
    this.stderrTail = '';
    this._destroying = false;
  }

  async start() {
    if (this.proc) return;
    try {
      fs.unlinkSync(this.socketPath);
    } catch (e) { /* ignore */ }
    let spawnError = null;
    // 注意：不要加 windowsHide —— mpv 是 GUI 程序，该标志会把它的窗口藏起来
    // （Linux 上该选项无效果；Windows 上 libuv 会显式传 SW_HIDE，导致 mpv 进程在跑但窗口不显示）。
    this.proc = spawn(this.bin, this.args, { stdio: ['ignore', 'ignore', 'pipe'], env: cleanMpvEnv() });
    this.proc.on('error', (error) => {
      spawnError = error;
    });
    this.proc.stderr.on('data', (chunk) => {
      this.stderrTail = (this.stderrTail + chunk.toString('utf8')).slice(-2000);
    });
    this.proc.on('exit', (code, signal) => {
      this.exited = true;
      this._rejectAll(new MpvError('mpv 已退出'));
      this.emit('exit', { code, signal });
    });
    await this._connect(() => spawnError);
  }

  _connect(getSpawnError) {
    return new Promise((resolve, reject) => {
      const deadline = Date.now() + 10000;
      let lastError = null;
      const attempt = () => {
        if (getSpawnError && getSpawnError()) {
          const err = getSpawnError();
          reject(new MpvError(err.code === 'ENOENT' ? `找不到 mpv：${this.bin}` : `无法启动 mpv：${err.message}`));
          return;
        }
        if (Date.now() > deadline) {
          const tail = this.stderrTail.trim().split('\n').slice(-2).join('；');
          reject(new MpvError('连接 mpv 控制通道超时' + (tail ? '：' + tail : '')));
          return;
        }
        const socket = net.connect(this.socketPath);
        let settled = false;
        socket.once('connect', () => {
          settled = true;
          this.socket = socket;
          socket.setNoDelay(true);
          socket.on('data', (chunk) => this._onData(chunk));
          socket.on('error', () => { /* handled by close */ });
          socket.on('close', () => {
            this._rejectAll(new MpvError('mpv 控制通道已关闭'));
            this.emit('ipc-close');
          });
          resolve();
        });
        socket.once('error', (error) => {
          lastError = error;
          socket.destroy();
          if (!settled) setTimeout(attempt, 80);
        });
      };
      attempt();
    });
  }

  _onData(chunk) {
    this.buffer += chunk.toString('utf8');
    let index;
    while ((index = this.buffer.indexOf('\n')) >= 0) {
      const line = this.buffer.slice(0, index).trim();
      this.buffer = this.buffer.slice(index + 1);
      if (!line) continue;
      let message;
      try {
        message = JSON.parse(line);
      } catch (e) {
        continue;
      }
      if (message.request_id !== undefined) {
        const entry = this.pending.get(message.request_id);
        if (!entry) continue;
        this.pending.delete(message.request_id);
        clearTimeout(entry.timer);
        if (message.error && message.error !== 'success') {
          entry.reject(new MpvError(String(message.error)));
        } else {
          entry.resolve(message.data);
        }
      } else if (message.event) {
        if (message.event === 'property-change') {
          this.emit('property', message.name, message.data);
        }
        this.emit('event', message.event, message);
      }
    }
  }

  _rejectAll(error) {
    for (const entry of this.pending.values()) {
      clearTimeout(entry.timer);
      entry.reject(error);
    }
    this.pending.clear();
  }

  _send(payload) {
    if (!this.socket || this.socket.destroyed) throw new MpvError('mpv 未连接');
    this.socket.write(JSON.stringify(payload) + '\n');
  }

  command(...args) {
    return new Promise((resolve, reject) => {
      const id = this.nextId++;
      const timer = setTimeout(() => {
        if (this.pending.has(id)) {
          this.pending.delete(id);
          reject(new MpvError('mpv 命令超时'));
        }
      }, 10000);
      this.pending.set(id, { resolve, reject, timer });
      try {
        this._send({ command: args, request_id: id });
      } catch (error) {
        clearTimeout(timer);
        this.pending.delete(id);
        reject(error);
      }
    });
  }

  async setProperty(name, value) {
    await this.command('set_property', name, value);
  }

  async getProperty(name) {
    return this.command('get_property', name);
  }

  async observe(id, name) {
    await this.command('observe_property', id, name);
  }

  async destroy() {
    this._destroying = true;
    this._rejectAll(new MpvError('mpv 已关闭'));
    try {
      if (this.socket && !this.socket.destroyed) {
        await Promise.race([this.command('quit').catch(() => {}), sleep(600)]);
      }
    } catch (e) { /* ignore */ }
    try { if (this.socket) this.socket.destroy(); } catch (e) { /* ignore */ }
    if (this.proc && this.proc.exitCode === null && !this.proc.signalCode) {
      try { this.proc.kill('SIGTERM'); } catch (e) { /* ignore */ }
      await Promise.race([
        new Promise((resolve) => this.proc.once('exit', resolve)),
        sleep(800),
      ]);
      if (this.proc.exitCode === null && !this.proc.signalCode) {
        try { this.proc.kill('SIGKILL'); } catch (e) { /* ignore */ }
      }
    }
    try { fs.unlinkSync(this.socketPath); } catch (e) { /* ignore */ }
    this.socket = null;
    this.proc = null;
    this.exited = true;
  }
}

module.exports = { MpvSession, MpvError, buildMpvArgs, makeSocketPath, cleanMpvEnv };

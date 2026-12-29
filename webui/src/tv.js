'use strict';

const { EventEmitter } = require('events');
const { AppError, clone, nowMs, truncate } = require('./util');

/** 电视大屏导航键：由服务端转发给 TV 页面，由 TV 页面负责焦点移动。 */
const NAV_KEYS = ['up', 'down', 'left', 'right', 'select', 'menu', 'back', 'home'];
/** 播放控制键：由服务端直接调用 App.control() 驱动 mpv / 浏览器播放器。 */
const PLAYBACK_KEYS = [
  'playPause', 'play', 'pause', 'stop', 'next', 'prev',
  'volumeUp', 'volumeDown', 'mute', 'forward', 'backward', 'fullscreen',
];
const ALL_KEYS = NAV_KEYS.concat(PLAYBACK_KEYS);

/**
 * TV 模式会话：手机遥控器与电视大屏之间的一层轻量消息总线。
 *
 * - 所有按键/搜索都带单调递增 seq，TV 页面据此去重，避免 SSE 重连后重复执行。
 * - TV 页面把当前浏览位置上报到 status，手机遥控器据此显示"正在浏览"。
 * - 不保存任何敏感信息；状态仅存在于内存，服务重启即清空。
 */
class TvSession extends EventEmitter {
  constructor() {
    super();
    this.seq = 0;
    this.lastCommand = null;
    this.status = {
      view: 'home',
      title: '',
      subtitle: '',
      poster: '',
      updatedAt: 0,
    };
  }

  _nextCommand(command) {
    this.seq += 1;
    this.lastCommand = Object.assign({ seq: this.seq, at: nowMs() }, command);
    this.emit('command', clone(this.lastCommand));
    return this.getState();
  }

  press(key, source = 'remote') {
    if (!ALL_KEYS.includes(key)) throw new AppError('不支持的遥控按键：' + key, 400);
    return this._nextCommand({ key, source: String(source || 'remote').slice(0, 32) });
  }

  search(keyword) {
    const key = String(keyword == null ? '' : keyword).trim();
    if (!key) throw new AppError('请输入搜索关键词', 400);
    return this._nextCommand({ key: 'search', keyword: truncate(key, 200) });
  }

  report(patch) {
    if (!patch || typeof patch !== 'object' || Array.isArray(patch)) throw new AppError('上报格式无效', 400);
    this.status = {
      view: truncate(String(patch.view == null ? '' : patch.view).trim(), 40),
      title: truncate(String(patch.title == null ? '' : patch.title).trim(), 300),
      subtitle: truncate(String(patch.subtitle == null ? '' : patch.subtitle).trim(), 300),
      poster: truncate(String(patch.poster == null ? '' : patch.poster).trim(), 2000),
      updatedAt: nowMs(),
    };
    this.emit('status', clone(this.status));
    return clone(this.status);
  }

  getState() {
    return {
      seq: this.seq,
      lastCommand: clone(this.lastCommand),
      status: clone(this.status),
      keys: ALL_KEYS.slice(),
    };
  }
}

module.exports = { TvSession, NAV_KEYS, PLAYBACK_KEYS, ALL_KEYS };

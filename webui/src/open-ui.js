'use strict';

// 启动 WebUI 界面时选择打开方式：
//  - 独立桌面窗口（qt/picktv-app，Linux）：自带 app_id/任务栏图标，不并入浏览器；
//  - 默认浏览器（xdg-open 等）：没有独立窗口程序或不在图形会话时的回退。

const fs = require('fs');
const path = require('path');
const { openBrowserCommand } = require('./platform');

const OPEN_MODES = new Set(['auto', 'window', 'browser']);

function normalizeOpenMode(value) {
  const mode = String(value || '').trim().toLowerCase();
  return OPEN_MODES.has(mode) ? mode : '';
}

function hasGuiSession({ platform = process.platform, env = process.env } = {}) {
  if (platform !== 'linux') return false;
  if (env && (env.WAYLAND_DISPLAY || env.DISPLAY)) return true;
  const type = String((env && env.XDG_SESSION_TYPE) || '').toLowerCase();
  return type === 'wayland' || type === 'x11';
}

function appWindowCandidates({ appRoot = '', platform = process.platform } = {}) {
  if (platform !== 'linux' || !appRoot) return [];
  return [
    path.join(appRoot, 'picktv-app'),
    path.join(appRoot, 'qt', 'build', 'picktv-app'),
  ];
}

/** 解析独立窗口可执行文件：PICKTV_WEBUI_APP 显式指定优先，其次安装目录与开发构建目录。 */
function resolveAppWindowBin({ appRoot = '', env = process.env, platform = process.platform, exists = (f) => fs.existsSync(f) } = {}) {
  const explicit = String((env && env.PICKTV_WEBUI_APP) || '').trim();
  if (explicit && exists(explicit)) return explicit;
  for (const candidate of appWindowCandidates({ appRoot, platform })) {
    if (exists(candidate)) return candidate;
  }
  return '';
}

/**
 * 决定用独立窗口还是浏览器打开：
 *  - mode='browser'：始终浏览器；
 *  - mode='window'：独立窗口优先，找不到程序或没有图形会话时回退浏览器并给出 note；
 *  - mode='auto'（默认）：Linux 图形会话且有独立窗口程序 → 独立窗口，否则浏览器。
 */
function resolveOpenTarget({ mode = 'auto', url, appRoot = '', env = process.env, platform = process.platform, exists = (f) => fs.existsSync(f) } = {}) {
  const wanted = normalizeOpenMode(mode) || 'auto';
  const appBin = resolveAppWindowBin({ appRoot, env, platform, exists });
  const gui = hasGuiSession({ platform, env });
  if (wanted !== 'browser' && appBin && gui) {
    return { type: 'window', file: appBin, args: ['--url', String(url)] };
  }
  const browser = openBrowserCommand(url, platform);
  let note = '';
  if (wanted === 'window' && !gui) note = '当前没有图形会话，改用默认浏览器打开';
  else if (wanted === 'window' && !appBin) note = '未找到独立窗口程序，改用默认浏览器打开';
  return { type: 'browser', file: browser.file, args: browser.args, note };
}

module.exports = {
  OPEN_MODES,
  normalizeOpenMode,
  hasGuiSession,
  appWindowCandidates,
  resolveAppWindowBin,
  resolveOpenTarget,
};

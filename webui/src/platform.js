'use strict';

// Windows / 跨平台辅助：数据目录、内置 mpv 与 ffmpeg 探测。
// 所有函数都支持注入 platform/exists/env，便于在 Linux 上做单元测试。

const os = require('os');
const path = require('path');
const fs = require('fs');

function isWindows(platform = process.platform) {
  return platform === 'win32';
}

/** 默认数据目录：Windows 用 %APPDATA%\picktv-webui，其余沿用 XDG 约定。 */
function defaultDataDir({ platform = process.platform, env = process.env, home = os.homedir() } = {}) {
  if (platform === 'win32') {
    const base = env.APPDATA || path.join(home, 'AppData', 'Roaming');
    return path.join(base, 'picktv-webui');
  }
  const base = env.XDG_DATA_HOME || path.join(home, '.local', 'share');
  return path.join(base, 'picktv-webui');
}

/**
 * 解析 mpv 可执行文件：
 * 1. 设置里显式填写的路径（非默认值 'mpv'）优先；
 * 2. Windows 下尝试内置的 runtime/mpv/mpv.exe（随 Windows 版打包）；
 * 3. 回退到 PATH 上的 mpv。
 */
function resolveMpvBin({ configured = '', appRoot = '', platform = process.platform, exists = (f) => fs.existsSync(f) } = {}) {
  const configuredPath = String(configured || '').trim();
  if (configuredPath && configuredPath !== 'mpv') return configuredPath;
  if (platform === 'win32' && appRoot) {
    const bundled = path.join(appRoot, 'runtime', 'mpv', 'mpv.exe');
    if (exists(bundled)) return bundled;
  }
  return 'mpv';
}

/**
 * 解析浏览器模式按需转码用的 ffmpeg/ffprobe：
 * 显式配置/环境变量优先；Windows 下尝试内置的 runtime/ffmpeg/{ffmpeg,ffprobe}.exe；
 * 都没有则回退 PATH。
 */
function resolveFfmpegBins({ appRoot = '', platform = process.platform, env = process.env, exists = (f) => fs.existsSync(f) } = {}) {
  const result = {
    ffmpeg: String((env && env.PICKTV_TRANSCODE_FFMPEG) || 'ffmpeg').trim(),
    ffprobe: String((env && env.PICKTV_TRANSCODE_FFPROBE) || 'ffprobe').trim(),
  };
  if (platform === 'win32' && appRoot && !env.PICKTV_TRANSCODE_FFMPEG && !env.PICKTV_TRANSCODE_FFPROBE) {
    const ffmpeg = path.join(appRoot, 'runtime', 'ffmpeg', 'ffmpeg.exe');
    const ffprobe = path.join(appRoot, 'runtime', 'ffmpeg', 'ffprobe.exe');
    if (exists(ffmpeg) && exists(ffprobe)) {
      result.ffmpeg = ffmpeg;
      result.ffprobe = ffprobe;
    }
  }
  return result;
}

/** 启动系统默认浏览器打开 URL（Windows 用 rundll32，避开 cmd start 的引号坑）。 */
function openBrowserCommand(url, platform = process.platform) {
  if (platform === 'win32') {
    return { file: 'rundll32', args: ['url.dll,FileProtocolHandler', String(url)] };
  }
  if (platform === 'darwin') return { file: 'open', args: [String(url)] };
  return { file: 'xdg-open', args: [String(url)] };
}

module.exports = {
  isWindows,
  defaultDataDir,
  resolveMpvBin,
  resolveFfmpegBins,
  openBrowserCommand,
};

'use strict';

/**
 * Docker / 远程（浏览器本地解码）模式的外置播放器交接。
 *
 * 思路对齐 Linux 本机 mpv 模式：视频不在浏览器里解码，而是把服务端签名流地址
 * （以及同一份弹幕 ASS 字幕、续播位置）交给手机上的外置 mpv 类播放器：
 *  - Android：mpv-android（package is.xyz.mpv），通过 Chrome 支持的 intent:// 唤起；
 *  - iOS 18+：Outplayer（mpv/ffmpeg 内核），通过 x-callback-url 唤起，支持
 *    url / position / subtitle 参数，并在关闭播放器后回调浏览器页面。
 * 这里只生成深链与 MIME，不发起任何网络请求。
 */

const EXTERNAL_DEFAULT_MIME = 'video/mp4';
const HLS_MIME = 'application/vnd.apple.mpegurl';

function cleanOrigin(value) {
  const text = String(value == null ? '' : value).trim();
  if (!text) return '';
  try {
    const parsed = new URL(text);
    if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') return '';
    if (parsed.username || parsed.password) return '';
    return parsed.origin;
  } catch (e) {
    return '';
  }
}

/** 识别客户端平台：显式 platform 优先，其次按 UA 判断。 */
function detectPlatform(platform, userAgent) {
  const explicit = String(platform == null ? '' : platform).trim().toLowerCase();
  if (explicit === 'android') return 'android';
  if (explicit === 'ios' || explicit === 'iphone' || explicit === 'ipad' || explicit === 'ipados') return 'ios';
  if (explicit === 'other' || explicit === 'desktop' || explicit === 'pc' || explicit === 'web') return 'other';
  const ua = String(userAgent || '');
  if (/android/i.test(ua)) return 'android';
  if (/iphone|ipad|ipod/i.test(ua)) return 'ios';
  return '';
}

/** 平台 -> 默认外置播放器（copy 表示只返回地址，由用户手动打开）。 */
function resolveExternalTarget(platform) {
  if (platform === 'android') return 'mpv-android';
  if (platform === 'ios') return 'outplayer';
  return 'copy';
}

function externalTargetLabel(target) {
  if (target === 'mpv-android') return 'mpv-android';
  if (target === 'outplayer') return 'Outplayer';
  return '外置播放器';
}

/**
 * Outplayer x-callback-url（iOS 18+）：
 *   outplayer://x-callback-url/play?url=...&position=<秒>&subtitle=<ASS 地址>
 *     &x-success=<返回地址>&x-error=<返回地址>&x-cancel=<返回地址>
 * 参考社区用法：url 必填；position 为非负整数秒；subtitle 为 HTTP(S) 字幕地址；
 * x-success 在用户关闭播放器后打开，Outplayer 会把视频信息作为查询参数追加回来。
 */
function buildOutplayerUrl({ streamUrl, subtitleUrl = '', positionMs = 0, returnUrl = '' } = {}) {
  if (!streamUrl) throw new Error('缺少视频流地址');
  const parts = [];
  const add = (key, value) => {
    if (value === undefined || value === null || value === '') return;
    parts.push(`${key}=${encodeURIComponent(String(value))}`);
  };
  add('url', streamUrl);
  const seconds = Math.floor(Math.max(0, Number(positionMs) || 0) / 1000);
  if (seconds > 0) add('position', String(seconds));
  add('subtitle', subtitleUrl);
  add('x-success', returnUrl);
  add('x-cancel', returnUrl);
  add('x-error', returnUrl);
  return 'outplayer://x-callback-url/play?' + parts.join('&');
}

/**
 * mpv-android intent URL（Android Chrome）：
 *   intent://<host><path>#Intent;scheme=http;type=video/mp4;package=is.xyz.mpv;
 *     S.browser_fallback_url=<未安装时打开的页面>;i.position=<毫秒>;S.title=<标题>;end
 * mpv-android 的 http/https intent-filter 要求带 MIME 类型（video/* 或
 * application/vnd.apple.mpegurl），签名流地址没有扩展名，所以必须显式给 type。
 */
function buildAndroidMpvUrl({
  streamUrl,
  streamType = '',
  fallbackUrl = '',
  positionMs = 0,
  title = '',
  packageName = 'is.xyz.mpv',
} = {}) {
  if (!streamUrl) throw new Error('缺少视频流地址');
  let parsed;
  try {
    parsed = new URL(streamUrl);
  } catch (e) {
    throw new Error('视频流地址无效');
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    throw new Error('仅支持 http/https 视频流');
  }
  let path = parsed.pathname || '/';
  if (parsed.search) path += parsed.search;
  const mime = streamType === 'hls' ? HLS_MIME : EXTERNAL_DEFAULT_MIME;
  const fragments = [
    `scheme=${parsed.protocol.slice(0, -1)}`,
    `type=${mime}`,
    `package=${packageName}`,
  ];
  if (fallbackUrl) fragments.push(`S.browser_fallback_url=${encodeURIComponent(fallbackUrl)}`);
  // mpv-android 支持 position（Int，毫秒）与 title（String）extra：导入起播进度与标题
  const startMs = Math.round(Number(positionMs) || 0);
  if (startMs > 0) fragments.push(`i.position=${startMs}`);
  if (title) fragments.push(`S.title=${encodeURIComponent(String(title))}`);
  return `intent://${parsed.host}${path}#Intent;${fragments.join(';')};end`;
}

module.exports = {
  cleanOrigin,
  detectPlatform,
  resolveExternalTarget,
  externalTargetLabel,
  buildOutplayerUrl,
  buildAndroidMpvUrl,
  EXTERNAL_DEFAULT_MIME,
  HLS_MIME,
};

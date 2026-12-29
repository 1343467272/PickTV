'use strict';

// 幂等地把设置切到 SteamOS 风格 TV 模式（启动器每次开机都会执行，可重复运行）：
//  - tv.defaultMode = true        后端默认打开 TV 界面，并监听 0.0.0.0 方便手机遥控
//  - playback.autoFullscreen = true  mpv 起播/切集自动全屏
// 只写这两个键，其余键由 SettingsStore 用默认值合并，不会破坏已有配置。

const fs = require('fs');
const path = require('path');

const dataDir = process.env.PICKTV_WEBUI_DATA || path.join(__dirname, 'data');
const file = path.join(dataDir, 'settings.json');

fs.mkdirSync(dataDir, { recursive: true });

let settings = {};
try {
  const parsed = JSON.parse(fs.readFileSync(file, 'utf8'));
  if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) settings = parsed;
} catch (e) { /* 首次启动：文件不存在或损坏，使用空对象 */ }

settings.playback = Object.assign({}, settings.playback, { autoFullscreen: true });
settings.tv = Object.assign({}, settings.tv, { defaultMode: true });

fs.writeFileSync(file, JSON.stringify(settings, null, 2));
process.stdout.write('TV 设置已就绪\n');

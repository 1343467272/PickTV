const fs = require('fs');
const path = require('path');
const http = require('http');
const https = require('https');
const crypto = require('crypto');

const baseDir = __dirname;
const erxiaoJs = path.join(baseDir, 'cat_spider_server.js');
const erxiaoMd5File = path.join(baseDir, 'cat_spider_server.js.md5');
const douerJs = path.join(baseDir, 'douer_spider_server.js');
const douerMd5File = path.join(baseDir, 'douer_spider_server.js.md5');

// 引擎远程更新地址完全可选，不内置任何默认配置源；需要时通过环境变量提供。
const erxiaoUpdateUrls = {
  md5: process.env.PICKTV_ERXIAO_MD5_URL || '',
  script: process.env.PICKTV_ERXIAO_SCRIPT_URL || '',
};
const douerUpdateUrls = {
  md5: process.env.PICKTV_DOUER_MD5_URL || '',
  script: process.env.PICKTV_DOUER_SCRIPT_URL || '',
};

// Global flags required by CatVod engines
global.catServerFactory = undefined;
global.catDartServer = () => null;
// CatVod 引擎通过 messageToDart({action:"openInternalWebview"|"toast"|...}) 回调宿主，
// 其内部实现是向 catDartServerPort() 返回的端口 POST /msg。
// 原实现返回 0，导致所有回调被静默丢弃——典型表现：点“配置|中心”站点里的“扫码配置”时，
// 引擎请求宿主打开 /website 配置中心网页，WinUI 宿主收不到，网页打不开。
// 这里把回调端口指向控制网关（9980），由网关排队、.NET 宿主 /messages/pending 取走。
global.catDartServerPort = () => 9980;

let erxiaoStarted = false;
let douerStarted = false;

// messageToDart 消息队列：CatVod 引擎 → 控制网关 → .NET 宿主。
const pendingMessages = [];

// Dynamic custom spider engines registry: { [hash]: { port, app, started, md5 } }
const dynamicEngines = {};
let nextDynamicPort = 3100;

// Helper: HTTP request with Basic Auth, redirect following & User-Agent
function fetchHttp(targetUrl, timeoutMs = 25000) {
  const tryFetch = (urlToFetch) => {
    return new Promise((resolve, reject) => {
      try {
        const parsed = new URL(urlToFetch);
        const isHttps = parsed.protocol === 'https:';
        const client = isHttps ? https : http;

        const options = {
          hostname: parsed.hostname,
          port: parsed.port || (isHttps ? 443 : 80),
          path: parsed.pathname + parsed.search,
          method: 'GET',
          headers: {
            'User-Agent': 'okhttp/4.9.0',
            'Accept': '*/*'
          }
        };

        if (parsed.username || parsed.password) {
          const auth = Buffer.from(`${parsed.username}:${parsed.password}`).toString('base64');
          options.headers['Authorization'] = `Basic ${auth}`;
        }

        const req = client.request(options, (res) => {
          if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
            const redirectUrl = new URL(res.headers.location, urlToFetch).toString();
            return fetchHttp(redirectUrl, timeoutMs).then(resolve).catch(reject);
          }

          let data = '';
          res.on('data', chunk => data += chunk);
          res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, body: data }));
        });

        req.on('error', reject);
        req.setTimeout(timeoutMs, () => {
          req.destroy();
          reject(new Error(`HTTP request timeout (${timeoutMs}ms)`));
        });
        req.end();
      } catch (e) {
        reject(e);
      }
    });
  };

  // If raw.githubusercontent.com, fallback to fast mirrors if direct fails
  if (targetUrl.includes('raw.githubusercontent.com') && !targetUrl.includes('ghfast') && !targetUrl.includes('gh-proxy') && !targetUrl.includes('ghproxy') && !targetUrl.includes('gitmirror')) {
    return tryFetch(targetUrl).catch(err => {
      console.log(`[SpiderHost] Direct GitHub fetch failed (${err.message}), trying ghfast mirror...`);
      const mirror1 = `https://ghfast.top/${targetUrl}`;
      return tryFetch(mirror1, timeoutMs).catch(err2 => {
        console.log(`[SpiderHost] Mirror 1 failed (${err2.message}), trying gh-proxy mirror...`);
        const mirror2 = `https://gh-proxy.com/${targetUrl}`;
        return tryFetch(mirror2, timeoutMs).catch(err3 => {
          console.log(`[SpiderHost] Mirror 2 failed (${err3.message}), trying ghproxy.net...`);
          const mirror3 = `https://ghproxy.net/${targetUrl}`;
          return tryFetch(mirror3, timeoutMs);
        });
      });
    });
  }

  return tryFetch(targetUrl);
}

function getLocalFileMd5(filePath) {
  try {
    if (!fs.existsSync(filePath)) return '';
    const content = fs.readFileSync(filePath);
    return crypto.createHash('md5').update(content).digest('hex').toLowerCase();
  } catch {
    return '';
  }
}

let erxiaoInstance = null;
let douerInstance = null;

// Stop all spider engines to avoid port conflicts and clean environment variables
async function stopAllEngines(except = null) {
  delete process.env.DEV_HTTP_PORT;
  delete process.env.PORT;

  if (except !== 'erxiao' && erxiaoStarted && erxiaoInstance) {
    try {
      if (typeof erxiaoInstance.stop === 'function') await erxiaoInstance.stop();
    } catch (e) {
      console.log('[SpiderHost] erxiao stop error:', e.message);
    }
    erxiaoStarted = false;
    erxiaoInstance = null;
  }

  if (except !== 'douer' && douerStarted && douerInstance) {
    try {
      if (typeof douerInstance.stop === 'function') await douerInstance.stop();
    } catch (e) {
      console.log('[SpiderHost] douer stop error:', e.message);
    }
    douerStarted = false;
    douerInstance = null;
  }

  for (const h in dynamicEngines) {
    if (h !== except && dynamicEngines[h]?.started) {
      if (dynamicEngines[h]?.app && typeof dynamicEngines[h].app.stop === 'function') {
        try { await dynamicEngines[h].app.stop(); } catch (e) { console.log('[SpiderHost] dynamic stop error:', e.message); }
      }
      dynamicEngines[h].started = false;
    }
  }

  await new Promise(r => setTimeout(r, 250));
}

// Helper: Auto-patch compatibility issues in third-party CatVod / XPTV spider scripts
function patchSpiderScript(content) {
  if (!content) return '';
  let res = content
    .replace(/e\.config\.cms\?\.list/g, '(e.config?.cms?.list||[])')
    .replace(/e\.config\.cms/g, '(e.config?.cms||{})')
    .replace(/e\.config\.t4\?\.list/g, '(e.config?.t4?.list||[])')
    .replace(/e\.config\.t4/g, '(e.config?.t4||{})')
    .replace(/e\.config\.pans\.list/g, '(e.config?.pans?.list||[])')
    .replace(/e\.config\.pans/g, '(e.config?.pans||{})')
    .replace(/e\.config\.sites\.list/g, '(e.config?.sites?.list||[])')
    .replace(/e\.config\.sites/g, '(e.config?.sites||{})')
    .replace(/e\.config\.alist/g, '(e.config?.alist||{})')
    .replace(/e\.config\.emby/g, '(e.config?.emby||{})')
    .replace(/e\.config\.webdav/g, '(e.config?.webdav||{})')
    .replace(/e\.config\.danmu/g, '(e.config?.danmu||{})')
    .replace(/i\.config\.color/g, '(i.config?.color||[])')
    .replace(/i\.config\.danmu/g, '(i.config?.danmu||{})')
    .replace(/\(await rT\(i\.server\)\)\.autoPush/g, '((await rT(i.server))?.autoPush)');

  // Provide built-in fallback candidate domains for cloud-disk spiders when remote config is offline
  res = res.replace(
    /function NIr\(e,t\)\{let r=e\?\.config\?\.\[t\];return OIr\(r\)\}/g,
    `function NIr(e,t){
      let r=e?.config?.[t];
      let res=OIr(r);
      if (res.length > 0) return res;
      const defs = {
        wogg: ["https://www.wogg.link", "https://wogg.xxooo.cf", "https://wogg.net", "https://www.wogg.xyz", "https://wogg.fun"],
        muou: ["https://www.mumu.xyz", "https://mumu.la", "https://www.muouso.fun"],
        mumu: ["https://www.mumu.xyz", "https://mumu.la", "https://www.muouso.fun"],
        panlian: ["https://pinglian.lol", "https://pan.pinglian.lol"],
        qwmkv: ["https://www.qwmkv.com", "https://www.qwmkv.net"],
        yydsys: ["https://yydsys.top", "https://tv.yydsys.top"],
        rrdynb: ["https://www.rrdynb.com", "https://www.rrdyw.cc"],
        binhd: ["https://www.binhd.top", "https://binhd.vip"],
        huban: ["https://www.huban.link"]
      };
      return defs[t] || [];
    }`
  );

  return res;
}

// Helper: Probe a specific port for /config or /full-config
function probePort(port) {
  return new Promise((resolve) => {
    const req = http.get(`http://127.0.0.1:${port}/config?_t=${Date.now()}`, (res) => {
      let d = '';
      res.on('data', c => d += c);
      res.on('end', () => {
        try {
          const j = JSON.parse(d);
          if (j && (j.sites || j.video?.sites)) {
            resolve({ port, json: j });
            return;
          }
        } catch {}
        
        // Fallback check for /full-config (XPTV/JSTV bundles)
        const req2 = http.get(`http://127.0.0.1:${port}/full-config?_t=${Date.now()}`, (res2) => {
          let d2 = '';
          res2.on('data', c2 => d2 += c2);
          res2.on('end', () => {
            try {
              const j2 = JSON.parse(d2);
              if (j2 && (j2.sites || j2.video?.sites)) {
                resolve({ port, json: j2 });
                return;
              }
            } catch {}
            resolve(null);
          });
        });
        req2.on('error', () => resolve(null));
        req2.setTimeout(6000, () => { req2.destroy(); resolve(null); });
      });
    });
    req.on('error', () => resolve(null));
    req.setTimeout(6000, () => { req.destroy(); resolve(null); });
  });
}

// Helper: Dynamically find active config on any candidate port
async function waitForWorkingConfig(candidatePorts, maxTries = 40) {
  for (let i = 0; i < maxTries; i++) {
    for (const p of candidatePorts) {
      const res = await probePort(p);
      if (res) return res;
    }
    await new Promise(r => setTimeout(r, 350));
  }
  throw new Error(`爬虫引擎未能在超时时间内返回有效配置`);
}

// Helper: Poll spider engine /config until ready (up to 15 attempts, 200ms interval)
async function waitForConfig(port, maxTries = 15) {
  for (let i = 0; i < maxTries; i++) {
    const res = await probePort(port);
    if (res && res.json) return res.json;
    await new Promise(r => setTimeout(r, 200));
  }
  throw new Error(`爬虫引擎 (端口 ${port}) 未能在超时时间内返回有效配置`);
}

// 1. Start Erxiao Engine (Port 9988) on demand
async function startErxiao(forceCheck = false) {
  await stopAllEngines('erxiao');
  delete process.env.DEV_HTTP_PORT;
  process.env.PORT = '9988';
  process.env.HOST = '127.0.0.1';

  try {
    let needsDownload = !fs.existsSync(erxiaoJs);
    if (!needsDownload && erxiaoUpdateUrls.md5) {
      try {
        const md5Resp = await fetchHttp(erxiaoUpdateUrls.md5, 4000);
        const remoteMd5 = (md5Resp && md5Resp.body) ? md5Resp.body.trim().toLowerCase() : '';
        const localMd5 = getLocalFileMd5(erxiaoJs);
        if (remoteMd5 && remoteMd5.length === 32 && remoteMd5 !== localMd5) {
          console.log(`[SpiderHost] Erxiao remote update detected (Remote: ${remoteMd5}, Local: ${localMd5}). Downloading...`);
          needsDownload = true;
        }
      } catch (e) {
        console.log('[SpiderHost] Erxiao update check failed/skipped:', e.message);
      }
    }

    let downloadedNew = false;
    if (needsDownload) {
      if (!erxiaoUpdateUrls.script) {
        throw new Error('缺少 cat_spider_server.js，且未配置 PICKTV_ERXIAO_SCRIPT_URL');
      }
      console.log('[SpiderHost] Downloading Erxiao script...');
      const resp = await fetchHttp(erxiaoUpdateUrls.script, 25000);
      if (resp.body && resp.body.length > 5000) {
        fs.writeFileSync(erxiaoJs, resp.body);
        downloadedNew = true;
        console.log('[SpiderHost] Erxiao script updated successfully, size:', resp.body.length);
      }
    }

    if (!erxiaoStarted || downloadedNew) {
      if (erxiaoStarted && erxiaoInstance) {
        try {
          if (typeof erxiaoInstance.stop === 'function') {
            await erxiaoInstance.stop();
          }
        } catch (err) {
          console.log('[SpiderHost] Erxiao stop error:', err.message);
        }
        erxiaoStarted = false;
      }

      // Invalidate require cache to load fresh JS code from disk
      try {
        const resolved = require.resolve(erxiaoJs);
        delete require.cache[resolved];
      } catch { }

      delete process.env.DEV_HTTP_PORT;
      process.env.PORT = '9988';
      process.env.HOST = '127.0.0.1';
      const erxiaoApp = require(erxiaoJs);
      if (typeof erxiaoApp.start === 'function') {
        console.log('[SpiderHost] Starting Erxiao spider on port 9988...');
        await erxiaoApp.start(9988);
        erxiaoInstance = erxiaoApp;
        erxiaoStarted = true;
        console.log('[SpiderHost] Erxiao spider started successfully on http://127.0.0.1:9988');
      }
    }
  } catch (err) {
    console.error('[SpiderHost] Erxiao start error:', err.message);
    throw err;
  }
}

// 2. Start Douer Engine (Port 2333) on demand
async function startDouer(forceCheck = false) {
  await stopAllEngines('douer');
  delete process.env.DEV_HTTP_PORT;
  process.env.PORT = '2333';
  process.env.HOST = '127.0.0.1';

  try {
    let needsDownload = !fs.existsSync(douerJs);
    if (!needsDownload && douerUpdateUrls.md5) {
      try {
        const md5Resp = await fetchHttp(douerUpdateUrls.md5, 4000);
        const remoteMd5 = (md5Resp && md5Resp.body) ? md5Resp.body.trim().toLowerCase() : '';
        const localMd5 = getLocalFileMd5(douerJs);
        if (remoteMd5 && remoteMd5.length === 32 && remoteMd5 !== localMd5) {
          console.log(`[SpiderHost] Douer remote update detected (Remote: ${remoteMd5}, Local: ${localMd5}). Downloading...`);
          needsDownload = true;
        }
      } catch (e) {
        console.log('[SpiderHost] Douer update check failed/skipped:', e.message);
      }
    }

    let downloadedNew = false;
    if (needsDownload) {
      if (!douerUpdateUrls.script) {
        throw new Error('缺少 douer_spider_server.js，且未配置 PICKTV_DOUER_SCRIPT_URL');
      }
      console.log('[SpiderHost] Downloading Douer script...');
      const resp = await fetchHttp(douerUpdateUrls.script, 25000);
      if (resp.body && resp.body.length > 5000) {
        fs.writeFileSync(douerJs, resp.body);
        downloadedNew = true;
        console.log('[SpiderHost] Douer script updated successfully, size:', resp.body.length);
      }
    }

    if (!douerStarted || downloadedNew) {
      if (douerStarted && douerInstance) {
        try {
          if (typeof douerInstance.stop === 'function') {
            await douerInstance.stop();
          }
        } catch (err) {
          console.log('[SpiderHost] Douer stop error:', err.message);
        }
        douerStarted = false;
      }

      try {
        const resolved = require.resolve(douerJs);
        delete require.cache[resolved];
      } catch { }

      delete process.env.DEV_HTTP_PORT;
      process.env.PORT = '2333';
      process.env.HOST = '127.0.0.1';
      const douerApp = require(douerJs);
      if (typeof douerApp.start === 'function') {
        console.log('[SpiderHost] Starting Douer spider on port 2333...');
        await douerApp.start(2333);
        douerInstance = douerApp;
        douerStarted = true;
        console.log('[SpiderHost] Douer spider started successfully on http://127.0.0.1:2333');
      }
    }
  } catch (err) {
    console.error('[SpiderHost] Douer start error:', err.message);
    throw err;
  }
}

// 3. Start Control Gateway (Port 9980) for subscription loading & hot updates
const gateway = http.createServer(async (req, res) => {
  const reqUrl = new URL(req.url, 'http://127.0.0.1:9980');
  const pathname = reqUrl.pathname;

  res.setHeader('Access-Control-Allow-Origin', '*');
  res.setHeader('Access-Control-Allow-Methods', 'GET, POST, OPTIONS');
  res.setHeader('Access-Control-Allow-Headers', '*');

  if (req.method === 'OPTIONS') {
    res.writeHead(200);
    res.end();
    return;
  }

  // 3.0 CatVod 引擎的 messageToDart 回调（openInternalWebview / toast / getPlayInfo / danmuPush …）。
  // 引擎侧会 POST { action, opt } 到这里；先入队，再由 .NET 宿主 GET /messages/pending 取走。
  if (pathname === '/msg' && req.method === 'POST') {
    let body = '';
    req.on('data', d => body += d);
    req.on('end', () => {
      try {
        const msg = JSON.parse(body || '{}');
        pendingMessages.push(msg);
        // 兜底：宿主若长期不取（例如播放期的 getPlayInfo / danmuPush），只保留最近 200 条。
        if (pendingMessages.length > 200) {
          pendingMessages.splice(0, pendingMessages.length - 200);
        }
        console.log('[ControlGateway] messageToDart:', msg && msg.action ? msg.action : '(none)');
      } catch (e) {
        console.log('[ControlGateway] messageToDart parse error:', e.message);
      }
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end('{}');
    });
    return;
  }

  if (pathname === '/messages/pending') {
    const list = pendingMessages.splice(0, pendingMessages.length);
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify(list));
    return;
  }

  // 3.1 MPV Stream Redirect Handler for Multi-Episode Playlists
  if (pathname === '/play/redirect') {
    const siteKey = reqUrl.searchParams.get('siteKey') || '';
    const flag = reqUrl.searchParams.get('flag') || '';
    const playUrl = reqUrl.searchParams.get('url') || '';
    const apiBase = reqUrl.searchParams.get('apiBase') || 'http://127.0.0.1:9988';

    if (!playUrl) {
      res.writeHead(400, { 'Content-Type': 'text/plain' });
      res.end('Missing url parameter');
      return;
    }

    try {
      const spiderName = siteKey.replace('nodejs_', '').replace('csp_', '');
      const spiderEndpoint = `${apiBase.replace(/\/$/, '')}/spider/${spiderName}/3/play`;
      const postBody = JSON.stringify({ flag, id: playUrl, url: playUrl });

      const parsedUrl = new URL(spiderEndpoint);
      const reqSpider = http.request({
        hostname: parsedUrl.hostname,
        port: parsedUrl.port || 9988,
        path: parsedUrl.pathname,
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Content-Length': Buffer.byteLength(postBody)
        }
      }, spiderRes => {
        let d = '';
        spiderRes.on('data', c => d += c);
        spiderRes.on('end', () => {
          try {
            const playObj = JSON.parse(d);
            let realUrl = playObj.url || playUrl;
            if (Array.isArray(realUrl)) {
              const httpItem = realUrl.find(x => typeof x === 'string' && (x.startsWith('http://') || x.startsWith('https://') || x.includes('.m3u8') || x.includes('.mp4')));
              realUrl = httpItem || (realUrl.length > 1 ? realUrl[1] : realUrl[0]) || playUrl;
            } else if (typeof realUrl === 'object' && realUrl !== null) {
              const vals = Object.values(realUrl);
              const httpItem = vals.find(x => typeof x === 'string' && (x.startsWith('http://') || x.startsWith('https://')));
              realUrl = httpItem || vals[0] || playUrl;
            }
            res.writeHead(302, { 'Location': String(realUrl).trim() });
            res.end();
          } catch {
            res.writeHead(302, { 'Location': playUrl });
            res.end();
          }
        });
      });

      reqSpider.on('error', (e) => {
        console.log('[ControlGateway.Redirect] Error:', e.message);
        res.writeHead(302, { 'Location': playUrl });
        res.end();
      });

      reqSpider.setTimeout(8000, () => {
        reqSpider.destroy();
        res.writeHead(302, { 'Location': playUrl });
        res.end();
      });

      reqSpider.write(postBody);
      reqSpider.end();
    } catch (e) {
      console.log('[ControlGateway.Redirect] Error:', e.message);
      res.writeHead(302, { 'Location': playUrl });
      res.end();
    }
    return;
  }

// Helper: Strip JSON comments (JSON5 / loose TVBox JSON) and UTF-8 BOM
function stripJsonComments(jsonString) {
  if (!jsonString) return '';
  let str = jsonString.replace(/^\uFEFF/, '').trim();
  return str.replace(/\\"|"(?:\\"|[^"])*"|(\/\/.*|\/\*[\s\S]*?\*\/)/g, (m, g) => g ? "" : m);
}

// Helper: Parse any standard JSON, JSON5 (with comments), or Base64 TVBox config
function tryParseAnyJson(text) {
  if (!text) return null;
  text = text.replace(/^\uFEFF/, '').trim();
  try { return JSON.parse(text); } catch {}
  try {
    const clean = stripJsonComments(text);
    return JSON.parse(clean);
  } catch {}
  try {
    const cleanText = text.replace(/\s+/g, '');
    if (cleanText.startsWith('ey') || /^[A-Za-z0-9+/=]{30,}$/.test(cleanText)) {
      const decoded = Buffer.from(cleanText, 'base64').toString('utf8');
      try { return JSON.parse(decoded); } catch {}
      try { return JSON.parse(stripJsonComments(decoded)); } catch {}
    }
  } catch {}
  return null;
}

  if (pathname === '/subscription/load' || pathname === '/subscription/update') {
    let body = '';
    req.on('data', d => body += d);
    req.on('end', async () => {
      try {
        let subUrl = reqUrl.searchParams.get('url') || '';
        let isForce = reqUrl.searchParams.get('force') === 'true' || pathname === '/subscription/update';
        if (body) {
          try {
            const parsedBody = JSON.parse(body);
            if (parsedBody.url) subUrl = parsedBody.url;
            if (parsedBody.force) isForce = true;
          } catch {
            if (!subUrl) subUrl = body.trim();
          }
        }

        console.log(`[ControlGateway] Loading subscription (force: ${isForce}):`, subUrl);

        // Case A: Douer Dedicated CatVod Engine
        if (subUrl.includes('douer')) {
          await startDouer(isForce);
          const json = await waitForConfig(2333);
          const rawSites = json.video?.sites || json.sites || [];
          const sites = rawSites.map(s => ({
            ...s,
            apiBase: 'http://127.0.0.1:2333'
          }));
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ sites }));
          return;
        }

        // Case B: Erxiao Dedicated CatVod Engine
        if (subUrl.includes('erxiao')) {
          await startErxiao(isForce);
          const json = await waitForConfig(9988);
          const rawSites = json.video?.sites || json.sites || [];
          const sites = rawSites.map(s => ({
            ...s,
            apiBase: 'http://127.0.0.1:9988'
          }));
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ sites }));
          return;
        }

        // Case C: Single Direct CMS Site URL
        if (subUrl.includes('api.php') || subUrl.includes('/provide/vod') || subUrl.includes('/vod/')) {
          let hostname = 'CMS影视源';
          try { hostname = new URL(subUrl).hostname; } catch {}
          const singleSite = [{
            key: 'custom_cms_' + crypto.createHash('md5').update(subUrl).digest('hex').slice(0, 8),
            name: hostname,
            type: 1,
            api: subUrl,
            searchable: 1,
            quickSearch: 1,
            filterable: 1,
            apiBase: ''
          }];
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ sites: singleSite }));
          return;
        }

        // Case D: General Remote Subscription (JSON, Base64, JSON5, or Dynamic JS CatVod bundle)
        try {
          const fetchRes = await fetchHttp(subUrl);
          let rawText = fetchRes.body ? fetchRes.body.trim() : '';

          // Subcase 1: Standard JSON, Base64, or JSON5 TVBox Config
          const json = tryParseAnyJson(rawText);
          if (json && (json.sites || json.video?.sites)) {
            const rawSites = json.video?.sites || json.sites || [];
            // 通用 TVBox 配置里 api 以 csp_ 开头的站点由 9988 的 CatVod JS 引擎托管。
            // 该引擎原先只在专用引擎订阅时按需拉起，导致普通 JSON 配置里的
            // csp_* 站点请求 9988 时被拒（引擎冷启动）。这里补拉起；已运行则复用。
            const hasCspSites = rawSites.some(s => typeof s?.api === 'string' && s.api.toLowerCase().startsWith('csp_'));
            if (hasCspSites) {
              try {
                await startErxiao(false);
                console.log('[ControlGateway] Erxiao engine ready for csp_ sites:', subUrl);
              } catch (e) {
                console.log('[ControlGateway] Erxiao engine unavailable for csp_ sites:', e.message);
              }
            }
            const sites = rawSites.map(s => {
              const type = typeof s.type === 'number' ? s.type : 1;
              const api = s.api || '';
              const isDirectCms = type === 0 || type === 1 || api.startsWith('http://') || api.startsWith('https://');
              return {
                ...s,
                type,
                apiBase: isDirectCms ? '' : 'http://127.0.0.1:9988'
              };
            });
            res.writeHead(200, { 'Content-Type': 'application/json' });
            res.end(JSON.stringify({ sites }));
            return;
          }

          // Subcase 2: Generic CatVod JS Spider Bundle
          if (
            subUrl.endsWith('.md5') ||
            subUrl.endsWith('.js') ||
            rawText.includes('websiteBundle') ||
            rawText.includes('catServerFactory') ||
            rawText.includes('catDartServer') ||
            rawText.includes('function(module,exports')
          ) {
            let jsUrl = subUrl;
            if (subUrl.endsWith('.md5')) {
              jsUrl = subUrl.slice(0, -4);
            }

            let jsContent = rawText;
            if (subUrl.endsWith('.md5')) {
              const jsResp = await fetchHttp(jsUrl);
              jsContent = jsResp.body;
            }

            if (jsContent && jsContent.length > 5000) {
              const hash = crypto.createHash('md5').update(subUrl).digest('hex').slice(0, 10);
              const customPath = path.join(baseDir, `custom_spider_${hash}.js`);
              
              // Apply compatibility patches
              const patchedContent = patchSpiderScript(jsContent);
              fs.writeFileSync(customPath, patchedContent);

              // Stop Erxiao, Douer and other running dynamic engines to prevent port hijacking and false positive probes
              await stopAllEngines(hash);

              let engineInfo = dynamicEngines[hash];
              let actualPort;
              if (!engineInfo || !engineInfo.started) {
                const assignedPort = nextDynamicPort++;
                process.env.PORT = String(assignedPort);
                process.env.DEV_HTTP_PORT = String(assignedPort);
                process.env.HOST = '127.0.0.1';

                try {
                  const resolved = require.resolve(customPath);
                  delete require.cache[resolved];
                } catch {}

                const customApp = require(customPath);
                if (typeof customApp.start === 'function') {
                  console.log(`[SpiderHost] Starting dynamic CatVod spider engine on port ${assignedPort}...`);
                  try {
                    await customApp.start(assignedPort);
                  } catch (startErr) {
                    console.log(`[SpiderHost] app.start() warning: ${startErr.message}`);
                  }
                }

                // Probe candidate ports to locate actual listening port (assignedPort first, then standard ports)
                const probeList = [assignedPort, 9988, 9989, 9990, 9991, 10001, 10002, 3100, 3101, 3102];
                const found = await waitForWorkingConfig(probeList, 25);
                actualPort = found.port;
                dynamicEngines[hash] = { port: actualPort, app: customApp, started: true };
              } else {
                actualPort = engineInfo.port;
              }

              const cfgResp = await probePort(actualPort);
              const cfgJson = cfgResp ? cfgResp.json : (await waitForWorkingConfig([actualPort], 10)).json;
              const rawSites = cfgJson.video?.sites || cfgJson.sites || [];
              const sites = rawSites.map(s => ({
                ...s,
                apiBase: `http://127.0.0.1:${actualPort}`
              }));

              res.writeHead(200, { 'Content-Type': 'application/json' });
              res.end(JSON.stringify({ sites }));
              return;
            }
          }

          res.writeHead(400, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ error: '未能识别该订阅格式，请确认该地址为标准 TVBox/CatVod 订阅或 MacCMS 采集接口。' }));
        } catch (err) {
          res.writeHead(500, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ error: `解析异常: ${err.message}` }));
        }
      } catch (err) {
        res.writeHead(500, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ error: err.message }));
      }
    });
    return;
  }

  res.writeHead(404);
  res.end();
});

async function main() {
  gateway.listen(9980, '127.0.0.1', () => {
    console.log('[SpiderHost] Subscription Control Gateway listening on http://127.0.0.1:9980');
  });
}

main().catch(err => console.error('[SpiderHost Main Error]', err));

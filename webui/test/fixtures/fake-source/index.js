'use strict';

// 测试用 Node 点播源（node-source 协议的最小实现，零依赖）。
// 会被测试通过 .js.md5 清单下载、校验、并用 node-bootstrap.js 启动。

const http = require('http');
const fs = require('fs');
const path = require('path');

const PORT = Number(process.env.PORT || 0);
const HOST = process.env.HOST || '127.0.0.1';
const ORIGIN = `http://127.0.0.1:${PORT}`;

const lastInit = {};
const flakyDetailCalls = new Map();

function nextFlakyDetailCall(id) {
  const count = (flakyDetailCalls.get(id) || 0) + 1;
  flakyDetailCalls.set(id, count);
  return count;
}

function fixtureConfig() {
  try {
    return JSON.parse(fs.readFileSync(path.join(process.cwd(), 'fixture-config.json'), 'utf8')) || {};
  } catch (e) {
    return {};
  }
}

function streamFile(req, res, file) {
  let stat;
  try { stat = fs.statSync(file); } catch (e) { return sendText(res, 404, 'file missing'); }
  const type = file.endsWith('.mp4') ? 'video/mp4' : 'application/octet-stream';
  const range = req.headers.range;
  if (range) {
    const m = /bytes=(\d*)-(\d*)/.exec(range);
    if (m) {
      const start = m[1] ? Number(m[1]) : 0;
      const end = m[2] ? Math.min(Number(m[2]), stat.size - 1) : stat.size - 1;
      if (start <= end && start < stat.size) {
        res.writeHead(206, {
          'Content-Type': type, 'Accept-Ranges': 'bytes',
          'Content-Range': `bytes ${start}-${end}/${stat.size}`,
          'Content-Length': end - start + 1,
        });
        fs.createReadStream(file, { start, end }).pipe(res);
        return;
      }
    }
  }
  res.writeHead(200, { 'Content-Type': type, 'Accept-Ranges': 'bytes', 'Content-Length': stat.size });
  fs.createReadStream(file).pipe(res);
}
const requests = [];

function sendJson(res, status, value) {
  const body = JSON.stringify(value);
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(body) });
  res.end(body);
}

function sendText(res, status, text, type = 'text/plain; charset=utf-8') {
  res.writeHead(status, { 'Content-Type': type, 'Content-Length': Buffer.byteLength(text) });
  res.end(text);
}

function readJson(req) {
  return new Promise((resolve) => {
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      try {
        resolve(JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}'));
      } catch (e) {
        resolve({});
      }
    });
  });
}

function pic(name) {
  return `${ORIGIN}/imageProxy?url=${encodeURIComponent('https://img.example/' + name + '.jpg')}`;
}

function vod(id, name, extra = {}) {
  return Object.assign({
    vod_id: id,
    vod_name: name,
    vod_pic: pic(id),
    vod_remarks: '测试',
    type_name: '电影',
  }, extra);
}

const VODS = {
  v1: vod('v1', '测试影片一', { vod_pic: pic('v1') }),
  v2: vod('v2', '测试影片二', { vod_pic: 'https://img.example/p2.jpg' }),
};

function detailV1() {
  return {
    list: [{
      vod_id: 'v1',
      vod_name: '测试影片一',
      vod_pic: pic('v1'),
      vod_remarks: '测试备注',
      vod_year: '2025',
      vod_area: '大陆',
      vod_actor: '演员甲,演员乙',
      vod_director: '导演丙',
      vod_content: '<p>第一行简介<br>第二行&nbsp;简介</p>',
      type_name: '电影',
      vod_play_from: '线路一$$$线路二$$$空线路',
      vod_play_url: '第1集$ep1a#第2集$ep1b#第3集$ep1c$$$第1集$ep2a#第2集$ep2b$$$',
    }],
  };
}

function detailV2() {
  return {
    list: [{
      vod_id: 'v2',
      vod_name: '测试影片二',
      vod_pic: 'https://img.example/p2.jpg',
      vod_content: '简介二',
      vod_play_from: '默认',
      vod_play_url: '正片$only1',
    }],
  };
}

function danmakuXml(items) {
  return '<?xml version="1.0" ?>\n<i>\n' + items.map((item) => `    <d p="${item.time},${item.mode},25,${item.color || 16777215},1700000000,0,0,${item.id}">${item.text}</d>`).join('\n') + '\n</i>\n';
}

const DANMAKU_EP1 = danmakuXml([
  { time: 1.0, mode: 1, text: '顶 弹幕一 & <测试>', id: 101 },
  { time: 1.5, mode: 5, text: '顶部固定', color: 16711680, id: 102 },
  { time: 2.0, mode: 4, text: '底部固定', color: 255, id: 103 },
  { time: 2.5, mode: 1, text: '第二条滚动', id: 104 },
  { time: 3.0, mode: 7, text: '高级弹幕忽略', id: 105 },
  { time: 3.5, mode: 1, text: '', id: 106 },
  { time: 4.0, mode: 6, text: '逆向滚动', id: 107 },
]);

const DANMAKU_EP2 = danmakuXml([
  { time: 1.0, mode: 1, text: '第二集弹幕', id: 201 },
]);

function handleSpider(req, res, key, body, url) {
  if (key === 'mock') {
    if (url.pathname.endsWith('/home')) {
      const ext = lastInit['/spider/mock/3'];
      return sendJson(res, 200, {
        class: [
          { type_id: '1', type_name: '电影' },
          { type_id: '2', type_name: '剧集' },
        ],
        filters: {
          1: [{ key: 'area', name: '地区', value: [{ n: '全部', v: '' }, { n: '大陆', v: '大陆' }] }],
        },
        list: [
          vod('v1', '测试影片一', { vod_pic: pic('v1'), vod_remarks: 'ext:' + JSON.stringify(ext === undefined ? null : ext) }),
          vod('v2', '测试影片二', { vod_pic: 'https://img.example/p2.jpg', vod_remarks: '外部图' }),
          vod('v3', '测试影片三', { vod_pic: pic('v3'), vod_remarks: 'extra' }),
        ],
      });
    }
    if (url.pathname.endsWith('/homeVod')) {
      return sendJson(res, 404, { message: 'no homeVod' });
    }
    if (url.pathname.endsWith('/category')) {
      const page = Number(body.page) || 1;
      if (String(body.id) === '2') {
        return sendJson(res, 200, { page, pagecount: 2, list: [] });
      }
      const list = page === 1
        ? [vod('v1', `分类页${page}-A`, { vod_pic: pic('v1'), vod_remarks: `cat:${body.id}:${body.filter}:${JSON.stringify(body.extend || {})}` }), vod('v2', `分类页${page}-B`, { vod_pic: pic('v2') })]
        : [vod('v3', `分类页${page}-C`, { vod_pic: pic('v3') })];
      return sendJson(res, 200, { page, pagecount: 2, limit: 2, total: 3, list });
    }
    if (url.pathname.endsWith('/detail')) {
      if (String(body.id) === 'v1') return sendJson(res, 200, detailV1());
      if (String(body.id) === 'v2') return sendJson(res, 200, detailV2());
      if (String(body.id) === 'parse1') {
        return sendJson(res, 200, { list: [{ vod_id: 'parse1', vod_name: '需要解析', vod_play_from: '需解析', vod_play_url: `第1集$parsePage` }] });
      }
      if (String(body.id) === 'emptymsg') {
        return sendJson(res, 200, { list: [{ vod_id: 'emptymsg', vod_name: '无地址', vod_play_from: '默认', vod_play_url: '正片$emptyMsg' }] });
      }
      if (String(body.id) === 'errors') {
        return sendJson(res, 200, { list: [{ vod_id: 'errors', vod_name: '出错', vod_play_from: '默认', vod_play_url: '正片$error' }] });
      }
      if (String(body.id) === 'flaky' || String(body.id) === 'flakyPlay') {
        const id = String(body.id);
        const name = id === 'flaky' ? '线路恢复中' : '重试播放';
        if (nextFlakyDetailCall(id) === 1) {
          return sendJson(res, 200, { list: [{ vod_id: id, vod_name: name, vod_play_from: '', vod_play_url: '' }] });
        }
        return sendJson(res, 200, { list: [{ vod_id: id, vod_name: name, vod_play_from: '夸克原画', vod_play_url: '第1集$ep1a' }] });
      }
      return sendJson(res, 200, { list: [] });
    }
    if (url.pathname.endsWith('/search')) {
      if (String(body.key).includes('error')) return sendJson(res, 500, { message: '模拟搜索失败' });
      if (String(body.key) === '无结果') return sendJson(res, 200, { page: 1, pagecount: 0, list: [] });
      return sendJson(res, 200, {
        page: 1,
        pagecount: 1,
        list: [
          vod('v1', `${body.key} 结果一`, { vod_pic: pic('v1'), vod_remarks: `quick:${body.quick}` }),
          vod('v2', `${body.key} 结果二`, { vod_pic: pic('v2') }),
        ],
      });
    }
    if (url.pathname.endsWith('/play')) {
      const flag = String(body.flag || '');
      const id = String(body.id || '');
      const common = { parse: 0, header: { 'User-Agent': 'FixtureUA/1.0', Referer: 'https://ref.example/' } };
      const cfg = fixtureConfig();
      if (id === 'ep1a') return sendJson(res, 200, Object.assign({}, common, {
        url: cfg.mediaUrl || 'https://cdn.example.com/v1-ep1.m3u8?token=abc',
        subs: [{ name: '中文字幕', lang: 'zh', url: 'https://cdn.example.com/sub.srt' }],
        extra: { tag: 'ep1a' },
      }));
      if (id === 'ep1b') return sendJson(res, 200, { parse: 0, url: `${ORIGIN}/spider/mock/3/proxy/stream?x=1`, header: {} });
      if (id === 'ep1c') return sendJson(res, 200, { parse: 0, url: cfg.mediaUrl || 'https://cdn.example.com/v1-ep3.m3u8', header: {} });
      if (id === 'ep2a') return sendJson(res, 200, { parse: 0, url: cfg.mediaUrl || 'https://cdn.example.com/v1-line2.m3u8', header: {} });
      if (id === 'ep2b') return sendJson(res, 200, { parse: 0, url: cfg.mediaUrl || 'https://cdn.example.com/v1-line2-ep2.m3u8', header: {} });
      if (id === 'only1') return sendJson(res, 200, { parse: 0, url: cfg.mediaUrl || 'https://cdn.example.com/v2.mp4', header: { 'User-Agent': 'FixtureUA/1.0' } });
      if (id === 'parsePage') return sendJson(res, 200, { parse: 1, url: `${ORIGIN}/page/parse`, header: { Referer: 'https://ref.example/' } });
      if (id === 'emptyMsg') return sendJson(res, 200, { parse: 0, url: '', msg: '需要登录网盘' });
      if (id === 'error') return sendJson(res, 500, { message: '播放解析失败' });
      if (id === 'fakeFlv') return sendJson(res, 200, { parse: 0, url: `${ORIGIN}/spider/mock/3/proxy/fake.flv`, header: {} });
      return sendJson(res, 404, { message: '未知剧集: ' + flag + '/' + id });
    }
  }
  if (key === 'mocklive') {
    if (url.pathname.endsWith('/home')) {
      return sendJson(res, 200, {
        class: [{ type_id: 'L1', type_name: '热门直播' }],
        filters: {},
        list: [vod('live1', '测试直播间一', { vod_pic: pic('live1'), type_name: '直播' })],
      });
    }
    if (url.pathname.endsWith('/category')) {
      return sendJson(res, 200, {
        page: 1, pagecount: 2147483647,
        list: [
          vod('live1', '测试直播间一', { vod_pic: pic('live1') }),
          vod('live2', '测试直播间二', { vod_pic: pic('live2') }),
        ],
      });
    }
    if (url.pathname.endsWith('/detail')) {
      const id = String(body.id);
      const name = id === 'live2' ? '测试直播间二' : '测试直播间一';
      return sendJson(res, 200, {
        list: [{
          vod_id: id, vod_name: name, vod_pic: pic(id),
          vod_play_from: '原画$$$标清',
          vod_play_url: '原画720P30$live1#标清$live2$$$标清$live2',
        }],
      });
    }
    if (url.pathname.endsWith('/play')) {
      return sendJson(res, 200, {
        parse: 0,
        url: `${ORIGIN}/spider/mocklive/3/proxy/flv?rid=${encodeURIComponent(String(body.id || ''))}&rate=0`,
        format: 'video/x-flv',
        extra: { nodanmu: true },
      });
    }
    if (url.pathname.endsWith('/search')) return sendJson(res, 404, { message: 'not supported' });
  }
  if (key === 'baseset') {
    if (url.pathname.endsWith('/home')) {
      return sendJson(res, 200, {
        class: [{ type_id: 'setting', type_name: '配置中心' }],
        filters: {},
        list: [vod('config-center', '配置中心入口', { vod_id: 'config-center', vod_name: '配置中心入口' })],
      });
    }
    return sendJson(res, 404, { message: 'not found' });
  }
  return sendJson(res, 404, { message: 'unknown spider' });
}

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url, 'http://localhost');
  const pathname = url.pathname;
  requests.push(req.method + ' ' + pathname);
  if (req.method === 'GET' && pathname === '/health') {
    return sendJson(res, 200, { ok: true, name: 'fixture-node-source', port: PORT });
  }
  if (req.method === 'GET' && pathname === '/config') {
    return sendJson(res, 200, {
      spider: '',
      danmuSearchUrl: `${ORIGIN}/danmusearch`,
      video: {
        sites: [
          {
            key: 'nodejs_mock', name: '测试点播', type: 3, api: '/spider/mock/3',
            ext: '{"tag":"fixture"}', searchable: 1, quickSearch: 1, filterable: 1, indexs: 1,
            header: { 'X-Site': 'mock' },
          },
          { key: 'nodejs_mocklive', name: '测试直播', type: 3, api: '/spider/mocklive/3', searchable: 1 },
          { key: 'nodejs_baseset', name: '配置中心', type: 3, api: '/spider/baseset/3', searchable: 0 },
          { key: 'nodejs_disabled', name: '已隐藏站点', type: 3, api: '/spider/mock/3', enable: false },
        ],
      },
    });
  }
  if (req.method === 'GET' && pathname === '/imageProxy') {
    // 1x1 transparent PNG
    const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=', 'base64');
    res.writeHead(200, { 'Content-Type': 'image/png', 'Content-Length': png.length });
    res.end(png);
    return;
  }
  if (req.method === 'GET' && pathname === '/page/parse') {
    return sendText(res, 200, '<html><body><script>var player = {"url":"https:\\/\\/cdn.example.com\\/parsed\\/index.m3u8?sign=1"};</script></body></html>', 'text/html; charset=utf-8');
  }
  if (req.method === 'GET' && pathname === '/website') {
    return sendText(res, 200, '<!doctype html><html><body><h1>配置中心</h1><script>fetch("/website/api/ping").then(r=>r.text())</script></body></html>', 'text/html; charset=utf-8');
  }
  if (req.method === 'GET' && pathname === '/website/api/ping') {
    return sendJson(res, 200, { ok: true });
  }
  if (pathname === '/spider/mock/3/proxy/stream') {
    const cfg = fixtureConfig();
    if (cfg.mediaFile && fs.existsSync(cfg.mediaFile)) return streamFile(req, res, cfg.mediaFile);
    return sendText(res, 200, 'proxy-stream-ok');
  }
  if (pathname.startsWith('/spider/mocklive/3/proxy/')) {
    return sendText(res, 200, 'live-stream-bytes');
  }
  // danmaku endpoints
  if (req.method === 'GET' && pathname === '/danmusearch') {
    return sendText(res, 200, '<html><body>弹幕搜索 ' + (url.searchParams.get('keyword') || '') + '</body></html>', 'text/html; charset=utf-8');
  }
  if (req.method === 'GET' && pathname === '/danmusearch/api/search') {
    const keyword = String(url.searchParams.get('keyword') || '');
    if (keyword === '报错') return sendJson(res, 500, { code: 500, message: '弹幕搜索失败了', data: null });
    if (keyword === '无结果' || keyword === 'none') return sendJson(res, 200, { code: 200, message: 'success', data: { danmuapi: { name: '公共弹幕', data: [] } } });
    return sendJson(res, 200, {
      code: 200,
      message: 'success',
      data: {
        danmuapi: {
          name: '公共弹幕',
          data: [
            { Id: 'anime1', Name: '测试影片 第一季', SearchName: '测试影片', cover: 'https://img.example/anime1.jpg', source: 'fixture', Pages: [] },
            { Id: 'anime2', Name: '测试影片 第二季', SearchName: '测试影片', cover: '', source: 'fixture2', Pages: [] },
          ],
        },
      },
    });
  }
  if (req.method === 'GET' && pathname === '/danmusearch/api/episodes') {
    const animeId = String(url.searchParams.get('animeId') || '');
    const anime = String(url.searchParams.get('anime') || '');
    if (animeId !== 'anime1' && anime !== '测试影片') return sendJson(res, 200, { code: 200, message: 'success', data: [] });
    return sendJson(res, 200, {
      code: 200,
      message: 'success',
      data: [
        { Key: 'ep1', Name: '第1集', FileNum: 1, Url: 'https://v.example/1' },
        { Key: 'ep2', Name: '第2集', FileNum: 2, Url: 'https://v.example/2' },
      ],
    });
  }
  if (req.method === 'GET' && pathname === '/danmu/auto') {
    const name = String(url.searchParams.get('name') || '');
    const episode = Number(url.searchParams.get('episode') || 1);
    if (name.includes('自动弹幕报错')) return sendJson(res, 500, { message: '自动弹幕失败' });
    if (name.includes('无弹幕')) return sendText(res, 200, '<?xml version="1.0"?><i></i>', 'application/xml; charset=utf-8');
    if (episode >= 2) return sendText(res, 200, DANMAKU_EP2, 'application/xml; charset=utf-8');
    return sendText(res, 200, DANMAKU_EP1, 'application/xml; charset=utf-8');
  }
  if (req.method === 'GET' && pathname === '/danmu/manual') {
    const id = String(url.searchParams.get('id') || '');
    if (id === 'ep1') return sendText(res, 200, DANMAKU_EP1, 'application/xml; charset=utf-8');
    if (id === 'ep2') return sendText(res, 200, DANMAKU_EP2, 'application/xml; charset=utf-8');
    return sendJson(res, 500, { message: '弹幕不存在' });
  }
  // spider
  const spiderMatch = pathname.match(/^\/(spider\/[^/]+\/[^/]+)\/(init|home|homeVod|category|detail|search|play|action)$/);
  if (spiderMatch) {
    const base = '/' + spiderMatch[1];
    const action = spiderMatch[2];
    const body = req.method === 'POST' ? await readJson(req) : {};
    if (action === 'init') {
      lastInit[base] = body.ext === undefined ? null : body.ext;
      return sendJson(res, 200, { ok: true });
    }
    const key = spiderMatch[1].split('/')[1];
    return handleSpider(req, res, key, body, url);
  }
  sendJson(res, 404, { message: 'not found: ' + pathname });
});

server.listen(PORT, HOST, () => {
  console.log('fixture node source listening on ' + HOST + ':' + PORT);
});

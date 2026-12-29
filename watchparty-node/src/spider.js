'use strict';
// 一起看 CatVod/T4 蜘蛛站点表层：
//   POST /spider/<siteKey>[/<type>]/<action>   (action: init/home/homeVod/homeVideo/category/detail/search/play/support/test)
//   GET|POST /config、/full-config、/health、/check
// 协议已按本机内部运行时（wexfnw/CatVodSpiderios）实测：POST JSON body，CatVod JSON 响应。
const { normalizeHeaders } = require('./peekpro/resolver');

const ACTIONS = new Set(['init', 'home', 'homeVod', 'homeVideo', 'category', 'detail', 'search', 'play', 'support', 'test']);

function createSpiderHandlers(ctx) {
  const { cfg, store } = ctx;
  const driverAccess = () => ctx.driver;
  const resolverAccess = () => ctx.resolver;

  function siteKeyOf(seg) {
    // 接受 watchparty 或 nodejs_watchparty
    const k = String(seg || '');
    return k === cfg.spiderSiteKey ? k : (k === 'nodejs_' + cfg.spiderSiteKey ? 'nodejs_' + cfg.spiderSiteKey : null);
  }

  function roomToVodRow(room) {
    const media = room.playback.media || {};
    const title = media.title || media.vodName || ('房间 ' + room.code);
    let count = 0;
    try { count = store.participants(room.code, true).length; } catch (e) { /* ignore */ }
    return {
      vod_id: room.code,
      vod_name: '[一起看] ' + title,
      vod_pic: media.vodPic || '',
      vod_remarks: (count > 0 ? count + ' 人 · ' : '') + (room.playback.playing ? '播放中' : '已暂停'),
      vod_year: room.playback.playing ? '' : room.playback.positionMs ? '进度 ' + Math.floor((room.playback.positionMs || 0) / 1000) + 's' : '',
      vod_actor: '房主 ' + (room.hostId || ''),
      vod_time: String(room.createdAt || 0),
    };
  }

  function roomToDetailRow(room) {
    const media = room.playback.media || {};
    const episodes = Array.isArray(media.episodes) ? media.episodes.filter((e) => e && e.url) : [];
    let playUrl = '';
    if (episodes.length) playUrl = episodes.map((e) => e.name + '$' + e.url).join('#');
    else if (media.url) playUrl = media.url;
    else playUrl = room.code; // 占位：play 时按 siteKey/vodId 解析
    const row = roomToVodRow(room);
    row.vod_play_from = 'peekpro';
    row.vod_play_url = playUrl;
    row.vod_content = '一起看房间 ' + room.code + '（与本机 PeekPro 同步播放；通过「一起看」Web/客户端可进入聊天与控制）。';
    return row;
  }

  function activeRooms() {
    try { return store.activeRooms(); } catch (e) { return []; }
  }
  function findRoom(code) {
    try { return store.room(String(code || '').toUpperCase()); } catch (e) { return null; }
  }

  // 解析媒体 → {url, header}|{error}
  async function playMedia(media, episodeIndex) {
    if (media && typeof media.url === 'string' && media.url !== '') {
      return { url: media.url, header: normalizeHeaders(media.httpHeaders) };
    }
    const resolver = resolverAccess();
    if (!resolver) { console.warn('[spider] resolver 未就绪'); return { error: '解析器未就绪' }; }
    const r = await resolver.resolve(media, episodeIndex);
    if (!r.ok) { console.warn('[spider] 解析失败 r=', JSON.stringify(r)); return { error: r.error || '解析失败' }; }
    return { url: r.url, header: normalizeHeaders(r.headers) };
  }

  const handlers = {
    async init(req, res, body) { return {}; },
    async home(req, res, body) {
      return { class: [{ type_id: 'room', type_name: (cfg.spiderSiteName || '一起看') + '·房间' }], filters: {}, list: activeRooms().map(roomToVodRow) };
    },
    async homeVod(req, res, body) { return { class: [{ type_id: 'room', type_name: '一起看' }], list: activeRooms().map(roomToVodRow) }; },
    async homeVideo(req, res, body) { return { list: activeRooms().map(roomToVodRow) }; },
    async category(req, res, body) { return { class: [{ type_id: 'room', type_name: '一起看' }], filters: {}, list: activeRooms().map(roomToVodRow) }; },
    async search(req, res, body) {
      const wd = String((body && (body.wd || body.key || body.searchKey)) || '').trim().toUpperCase();
      const rooms = activeRooms();
      const matched = wd
        ? rooms.filter((r) => {
            const t = String((r.playback.media && (r.playback.media.title || r.playback.media.vodName)) || r.code).toUpperCase();
            return r.code === wd || t.includes(wd);
          })
        : rooms;
      return { list: matched.map(roomToVodRow) };
    },
    async detail(req, res, body) {
      const ids = body && (body.ids || body.id || body.vod_id || body.vodId);
      const code = (Array.isArray(ids) ? (ids[0] || '') : String(ids || '')).toUpperCase();
      const room = findRoom(code);
      if (!room) return { list: [] };
      // 触发本机驱动接入（PeekPro 本地播放 + 同步）
      try { if (driverAccess() && driverAccess().activateForRoom) driverAccess().activateForRoom(room.code, { nickname: '本机PeekPro' }); }
      catch (e) { console.warn('[spider] 驱动接入失败:', e.message); }
      return { list: [roomToDetailRow(room)] };
    },
    async play(req, res, body) {
      const b = body || {};
      const ids = b.ids || b.id || b.vod_id || b.vodId || b.url;
      const code = (Array.isArray(ids) ? (ids[0] || '') : String(ids || '')).toUpperCase();
      const fromCode = String(b.vod_play_url || b.url || '').toUpperCase();
      const roomCode = findRoom(code) ? code : (findRoom(fromCode) ? fromCode : '');
      const room = findRoom(roomCode);
      if (!room) return { error: '房间不存在或已关闭: ' + (code || '?') };
      const media = room.playback.media || {};
      const idx = typeof media.episodeIndex === 'number' ? media.episodeIndex : (typeof media.currentIndex === 'number' ? media.currentIndex : 0);
      // 选集：若 body 带明确 url（来自 detail 的 vod_play_url），且媒体有 episodes，按 episodeIndex
      const result = await playMedia(media, idx);
      if (result.error) return { error: result.error };
      try { if (driverAccess() && driverAccess().activateForRoom) driverAccess().activateForRoom(room.code, { nickname: '本机PeekPro' }); }
      catch (e) { /* ignore */ }
      return { parse: 0, url: result.url, header: result.header || {} };
    },
    async support(req, res, body) { return {}; },
    async test(req, res, body) { return { code: 0, msg: 'ok' }; },
  };

  return {
    siteKeyOf,
    // 路由分发：segments = ['spider', siteKey, (type), action]
    async dispatch(req, res, segments) {
      const method = req.method;
      if (method !== 'POST' && method !== 'GET') { res.writeHead(405); res.end(); return; }
      const key = siteKeyOf(segments[1]);
      if (!key) { res.writeHead(404, { 'Content-Type': 'application/json' }); res.end('{"error":"unknown site"}'); return; }
      let action = segments[segments.length - 1];
      // 兼容 /spider/<key>/<type>/<action> 与 /spider/<key>/<action>
      if (/^\d+$/.test(segments[2] || '')) {
        if (segments.length !== 4) { res.writeHead(404); res.end(); return; }
        action = segments[3];
      } else {
        if (segments.length !== 3) { res.writeHead(404); res.end(); return; }
        action = segments[2];
      }
      if (!ACTIONS.has(action)) { res.writeHead(404); res.end('{"error":"unknown action"}'); return; }
      let body = {};
      if (method === 'POST') {
        try {
          const raw = await readBody(req);
          body = raw ? JSON.parse(raw) : {};
        } catch (e) { body = {}; }
      } else {
        // GET 时从 query 提取常见参数
        const url = new URL(req.url, 'http://localhost');
        body = { wd: url.searchParams.get('wd'), ids: url.searchParams.get('ids'), pg: url.searchParams.get('pg'), page: url.searchParams.get('page') };
      }
      let result;
      try { result = await handlers[action](req, res, body); }
      catch (e) { result = { error: 'action error: ' + e.message }; }
      const json = JSON.stringify(result);
      res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(json) });
      res.end(json);
    },

    config() {
      const site = {
        key: 'nodejs_' + cfg.spiderSiteKey,
        name: cfg.spiderSiteName || '一起看',
        type: cfg.spiderType || 3,
        indexs: 1,
        enable: true,
        searchable: 1,
        quickSearch: 1,
        filterable: 1,
        changeable: 0,
        api: '/spider/' + cfg.spiderSiteKey + '/' + (cfg.spiderType || 3),
      };
      return { video: { sites: [site] } };
    },
    health() { return { ok: true, name: 'watchparty-node' }; },
    check() { return { run: true }; },
    resolveStatus(roomCode) {
      const resolver = resolverAccess();
      const driver = driverAccess();
      const room = findRoom(roomCode);
      const out = {
        active: !!(driver && driver.activeRoom === roomCode),
        siteKey: room ? (room.playback.media.siteKey || '') : '',
        resolved: false,
        error: null,
        internalPort: resolver ? (resolver.port || 0) : 0,
        sitesError: resolver ? (resolver.sitesError || null) : null,
      };
      if (resolver && driver && driver.lastResolve && driver.activeRoom === roomCode) {
        out.resolved = !!driver.lastResolve.ok;
        out.error = driver.lastResolve.error || null;
        out.siteName = driver.lastResolve.siteName || null;
      }
      return out;
    },
  };
}

function readBody(req) {
  return new Promise((resolve) => {
    const chunks = [];
    let size = 0;
    req.on('data', (c) => { size += c.length; if (size > 64 * 1024) { req.destroy(); resolve(''); return; } chunks.push(c); });
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', () => resolve(''));
  });
}

module.exports = { createSpiderHandlers };
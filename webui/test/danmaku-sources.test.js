'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const zlib = require('node:zlib');
const http = require('node:http');
const { App } = require('../src/app');
const { SettingsStore } = require('../src/store');
const title = require('../src/danmaku-title');
const sources = require('../src/danmaku-sources');
const { makeTempDir, startManifestServer, ensureSampleVideos, writeSourceFixtureConfig, waitFor } = require('./helpers');

function fakeHttp(routes) {
  const calls = [];
  return {
    calls,
    async call(call) {
      calls.push(call);
      for (const [needle, handler] of routes) {
        const matched = needle instanceof RegExp ? needle.test(call.url) : call.url.includes(needle);
        if (!matched) continue;
        let result;
        try { result = typeof handler === 'function' ? handler(call) : handler; } catch (e) { throw e; }
        if (result === undefined || result === null) throw new Error('HTTP 404');
        if (typeof result === 'number') throw new Error('HTTP ' + result);
        let payload = result;
        let headers = {};
        if (result && typeof result === 'object' && !Buffer.isBuffer(result) && ('body' in result || 'headers' in result || 'code' in result)) {
          payload = result.body === undefined ? '' : result.body;
          headers = result.headers || {};
          const code = result.code === undefined ? 200 : result.code;
          if (code < 200 || code >= 300) throw new Error('HTTP ' + code);
        }
        const buffer = Buffer.isBuffer(payload) ? payload : Buffer.from(typeof payload === 'string' ? payload : JSON.stringify(payload), 'utf8');
        return { code: 200, ok: true, buffer, text: buffer.toString('utf8'), headers };
      }
      throw new Error('HTTP 404');
    },
  };
}

function sampleXml(texts) {
  return `<?xml version="1.0"?><i>${texts.map((text, i) => `<d p="${i + 1},1,25,16777215">${text}</d>`).join('')}</i>`;
}

test('Android default danmaku sources and server policy', () => {
  assert.equal(sources.DEFAULT_API_SERVERS, 'https://danmu.cynn.top/cynnsq|炊烟袅袅,https://api.dandanplay.net');
  assert.equal(sources.DEFAULT_FALLBACK_SERVERS, 'https://dmku.hls.one,https://danmaku-api.152468.xyz');
  const api = sources.parseServerList(sources.DEFAULT_API_SERVERS);
  assert.deepEqual(api, ['https://danmu.cynn.top/cynnsq', 'https://api.dandanplay.net']);
  assert.deepEqual(sources.parseServerList('https://a.example.com|x,https://b.example.com#y,https://a.example.com/'), ['https://a.example.com', 'https://b.example.com']);
  assert.deepEqual(sources.extcommentServers(api, null), ['https://danmu.cynn.top/cynnsq']);
  assert.deepEqual(sources.fallbackServersFrom(sources.DEFAULT_FALLBACK_SERVERS, 'https://dmku.hls.one'), ['https://danmaku-api.152468.333'].map((s) => s.replace('.333', '.xyz')));
  assert.equal(sources.extcommentUrl('https://node.example.com/', 'a%20b'), 'https://node.example.com/api/v2/extcomment?url=a%20b');
  assert.equal(sources.fallbackUrl('https://fb.example.com/', 'a%20b'), 'https://fb.example.com/?ac=dm&url=a%20b');
  assert.equal(sources.urlEncode('庆余年 a&b'), '%E5%BA%86%E4%BD%99%E5%B9%B4%20a%26b');
  assert.equal(sources.percentDecode('%E5%BA%86%E4%BD%99%E5%B9%B4'), '庆余年');
});

test('title parser and episode matcher mirror Android defaults', () => {
  assert.equal(title.DEFAULT_TITLE_REPLACE, '[{"rules":[{"^〔(.-)〕":"%1"},{"^.*《(.-)》":"%1"}]}]');
  assert.equal(title.formatFileName('名侦探柯南 - 第123话'), '名侦探柯南 E123');
  assert.equal(title.formatFileName('Anime - 01 [1080p]'), 'Anime E01');
  assert.equal(title.formatFileName('Some Show S02E05 1080p'), 'Some Show S02E05');
  assert.equal(title.formatFileName('Movie.2019.1080p'), 'Movie (2019)');
  assert.equal(title.formatFileName('plain-name-without-episode'), null);
  assert.deepEqual(title.parseFileName('Some Show S02E05 1080p'), { name: 'Some Show', season: 2, episode: 5 });
  assert.equal(title.episodeNumber('[306.5MB][P02]2 房子租了不住是浪费！.mp4 【汉化日记】'), 2);
  assert.equal(title.episodeNumber('第10集'), 10);
  assert.equal(title.episodeNumber('S01E02'), 2);
  assert.equal(title.episodeNumber('no-episode-here'), null);
  assert.equal(title.titleReplace('〔测试动画〕', title.DEFAULT_TITLE_REPLACE), '测试动画');
  assert.equal(title.titleReplace('前缀《动画名》', title.DEFAULT_TITLE_REPLACE), '动画名');
  assert.equal(title.titleReplace('动画名', 'not-json'), '动画名');
  assert.equal(title.chineseToNumber('十二'), 12);
  assert.equal(title.numberToChinese(2), '二');
  assert.equal(title.numberToChinese(12), '十二');
  assert.deepEqual(title.parseTitle('庆余年 第二季'), { base: '庆余年', season: 2 });
  assert.ok(title.animeScore('庆余年', '庆余年第三季(2026)【电视剧】from tencent') > 0.5);
  assert.ok(title.animeScore('庆余年', '完全无关的剧名') < 0.3);
  const catalog = [
    { animeTitle: '庆余年', episodeNumber: 1, order: 0 },
    { animeTitle: '庆余年', episodeNumber: 2, order: 0 },
    { animeTitle: '其他剧', episodeNumber: 1, order: 1 },
  ];
  assert.equal(title.matchCatalog(catalog, '庆余年', 2).episodeNumber, 2);
  assert.equal(title.matchCatalog(catalog, '庆余年', null).episodeNumber, 1);
  assert.equal(title.normalizeAutoTitle('某剧【完结】 (2024)'), '某剧');
});

test('normalizeDanmaku handles XML, JSON comment and danmuku dialects', () => {
  const xml = sources.normalizeDanmaku(sampleXml(['hello', 'world']));
  assert.equal(xml.kind, 'xml');
  assert.equal(xml.comments.length, 2);
  assert.equal(xml.comments[0].text, 'hello');

  const arr = sources.normalizeDanmaku(JSON.stringify([{ c: '1.5,16777215,1,25', m: 'from json' }]));
  assert.equal(arr.kind, 'json');
  assert.equal(arr.comments[0].text, 'from json');
  assert.equal(arr.comments[0].time, 1.5);

  const comments = sources.normalizeDanmaku(JSON.stringify({ count: 1, comments: [{ p: '2,4,16711680', m: 'node' }] }));
  assert.equal(comments.comments[0].mode, 4);
  assert.equal(comments.comments[0].color, 16711680);

  const danmuku = sources.normalizeDanmaku(JSON.stringify({ danum: 1, danmuku: [[1.5, 'top', '#FF0000', null, 'fallback']] }));
  assert.equal(danmuku.comments[0].mode, 5);
  assert.equal(danmuku.comments[0].color, 0xff0000);
  const written = sources.commentsToXml(xml.comments);
  assert.ok(written.includes('<d p="1.00,1,25,16777215">hello</d>'));
});

test('site extractors resolve URLs with Android request shapes', async () => {
  const bili = fakeHttp([
    ['api.bilibili.com/x/player/pagelist', { body: { data: [{ cid: 999 }] } }],
    ['comment.bilibili.com/999.xml', sampleXml(['bili comment'])],
  ]);
  const r = await sources.forUrl(bili, 'https://www.bilibili.com/video/BV1xx411c7mD', { apiServers: ['https://node.example.com'], fallbackServers: [] });
  assert.equal(r.mode, 'site');
  assert.equal(r.server, 'bilibili');
  assert.equal(r.comments[0].text, 'bili comment');
  assert.equal(bili.calls.some((call) => call.url.includes('extcomment')), false);

  const bahamut = fakeHttp([
    ['ani.gamer.com.tw/ajax/danmuGet.php', (call) => {
      assert.equal(call.method, 'POST');
      assert.equal(call.body, 'sn=b');
      return [{ time: 15, position: 0, color: '#ff0000', text: 'bahamut' }, { time: 20, position: 1, color: 255, text: 'bottom' }];
    }],
  ]);
  const bh = await sources.SITE_SOURCES.find((s) => s.id === 'bahamut').fetch(bahamut, 'https://bahamut.akamaized.net/a:b:c/d');
  assert.equal(bh.length, 2);
  assert.equal(bh[0].time, 1.5);
  assert.equal(bh[0].color, 0xff0000);
  assert.equal(bh[1].mode, 4);

  const tencent = fakeHttp([
    ['dm.video.qq.com/barrage/base/v123', { body: { segment_index: { 1001: { segment_name: '1001/600' } } } }],
    ['dm.video.qq.com/barrage/segment/v123/1001/600', { body: { barrage_list: [{ time_offset: 1500, content: 'tencent', content_style: { color: '#00ff00', position: 2 } }] } }],
  ]);
  const tc = await sources.SITE_SOURCES.find((s) => s.id === 'tencent').fetch(tencent, 'https://v.qq.com/x/cover/abc.html?vid=v123');
  assert.equal(tc.length, 1);
  assert.equal(tc[0].time, 1.5);
  assert.equal(tc[0].mode, 5);
  assert.equal(tc[0].color, 0x00ff00);

  const iqiyi = fakeHttp([
    ['pcw-api.iq.com/api/decode/page1', { body: { data: 123456 } }],
    ['pcw-api.iqiyi.com/video/video/baseinfo/123456', { body: { data: { durationSec: 301, albumId: 'a1', channelId: 'c1' } } }],
    [/cmts\.iqiyi\.com\/bullet\/.*123456_300_1\.z/, { body: zlib.deflateSync(Buffer.from('<bulletInfo><content>iqiyi</content><showTime>2</showTime><color>#ff0000</color></bulletInfo>', 'utf8')) }],
  ]);
  const iq = await sources.SITE_SOURCES.find((s) => s.id === 'iqiyi').fetch(iqiyi, 'https://www.iqiyi.com/v_page1.html');
  assert.equal(iq.length, 1);
  assert.equal(iq[0].text, 'iqiyi');
  assert.equal(iq[0].time, 2);
});

test('danmaku chain: affinity, extcomment skip dandanplay and fallback order', async () => {
  const nodeResponse = { body: { count: 1, comments: [{ p: '1,1,16777215', m: 'node' }] } };
  const remembered = fakeHttp([['/api/v2/extcomment', nodeResponse]]);
  const r1 = await sources.forUrl(remembered, 'https://example.com/video.mp4', {
    apiServers: ['https://remembered.example.com', 'https://other.example.com'],
    fallbackServers: [],
    affinityServer: 'https://remembered.example.com',
    affinityMode: 'api',
  });
  assert.equal(r1.mode, 'api');
  assert.equal(r1.server, 'https://remembered.example.com');
  assert.equal(r1.comments[0].text, 'node');
  assert.equal(remembered.calls.length, 1);
  assert.equal(r1.isAffinityWorthRemembering(), true);

  const skip = fakeHttp([
    ['https://empty.example.com', { body: { count: 0, comments: [] } }],
    ['https://good.example.com', nodeResponse],
    ['api.dandanplay.net', nodeResponse],
  ]);
  const r2 = await sources.forUrl(skip, 'https://example.com/video.mp4', {
    apiServers: ['https://empty.example.com', 'https://api.dandanplay.net', 'https://good.example.com'],
    fallbackServers: [],
  });
  assert.equal(r2.server, 'https://good.example.com');
  assert.equal(skip.calls.some((call) => call.url.includes('api.dandanplay.net')), false);

  const fb = fakeHttp([
    ['https://first.example.com', { body: {} }],
    ['?ac=dm', { body: { danum: 1, danmuku: [[1.5, 'top', '#FF0000', null, 'fallback']] } }],
  ]);
  const r3 = await sources.forUrl(fb, 'https://example.com/video.mp4', {
    apiServers: ['https://first.example.com'],
    fallbackServers: ['https://f1.example.com', 'https://f2.example.com'],
  });
  assert.equal(r3.mode, 'fallback');
  assert.equal(r3.server, 'https://f1.example.com');
  assert.equal(r3.comments[0].text, 'fallback');
  assert.equal(r3.comments[0].mode, 5);
});

test('360kan strict association and LogVar catalogue matching resolve default sources', async () => {
  const search = {
    data: {
      longData: {
        rows: [{
          cat_name: '电视剧', en_id: '123', titleTxt: '某剧', year: '2024',
          playlinks: { qq: 'https://v.qq.com/x/cover/aaa.html', youku: 'https://v.youku.com/v_show/id_bbb.html' },
          seriesSite: 'qq',
          seriesPlaylinks: ['https://v.qq.com/x/cover/aaa/1.html', { url: 'https://v.qq.com/x/cover/aaa/2.html' }],
        }],
      },
    },
  };
  const parsed = sources.parseK360Search(JSON.stringify(search));
  assert.equal(parsed.items.length, 2);
  assert.equal(parsed.items[0].site, 'qq');
  const candidate = sources.chooseStrictK360(parsed, '某剧');
  assert.ok(candidate);
  assert.equal(candidate.site, 'qq');
  assert.equal(sources.chooseStrictK360(parsed, '别的剧'), null);
  assert.deepEqual(sources.buildAutoSearchTitles('某剧 S02 (2024)', false, null), ['某剧', '某剧 S02']);
  assert.deepEqual(sources.buildAutoSearchTitles('Some Show (2024)', true, '某剧'), ['某剧', 'Some Show']);
  assert.equal(sources.parseK360EpisodesV2(JSON.stringify({
    code: 0, data: [{ seriesHTML: { seriesPlaylinks: ['x', { url: 'https://example.com/ep2' }] } }],
  }), 'https://playlink')[1].url, 'https://example.com/ep2');
  assert.deepEqual(sources.parseK360EpisodesV1(JSON.stringify({
    data: { allepidetail: { qq: [{ playlink_num: '1', url: 'https://e1' }] } },
  }), 'qq'), [{ index: 1, url: 'https://e1' }]);

  const http360 = fakeHttp([
    ['api.so.360kan.com/index', search],
    ['?ac=dm', { body: { danum: 1, danmuku: [[1.5, 'top', '#FF0000', null, 'extra-danmaku']] } }],
  ]);
  const extra = await sources.forTitleAssociation(http360, '某剧', 2, { fallbackServers: ['https://f1.example.com'], apiServers: [], autoSearchAssociate: true });
  assert.equal(extra.mode, 'extra');
  assert.equal(extra.candidate.site, 'qq');
  assert.equal(extra.playlink, 'https://v.qq.com/x/cover/aaa/2.html');
  assert.equal(extra.comments[0].text, 'extra-danmaku');

  const catHttp = fakeHttp([
    ['/api/v2/search/anime', { body: { animes: [{ animeId: 123, animeTitle: '庆余年', source: 'mock' }] } }],
    ['/api/v2/bangumi/123', { body: { bangumi: { animeTitle: '庆余年', episodes: [{ episodeId: 'e1', episodeTitle: '第1集', episodeNumber: '1' }, { episodeId: 'e2', episodeTitle: '第2集', episodeNumber: '2' }] } } }],
    ['/api/v2/comment/e2', sampleXml(['catalog-ep2'])],
  ]);
  const options = { apiServers: ['https://danmu.cynn.top/cynnsq'], fallbackServers: [] };
  const cat = await sources.searchCatalogue(catHttp, options, '庆余年', '第2集', 2);
  assert.equal(cat.item.episodeId, 'e2');
  assert.equal(cat.server, 'https://danmu.cynn.top/cynnsq');
  const cats = await sources.fetchCatalogueComments(catHttp, cat.item);
  assert.equal(cats[0].text, 'catalog-ep2');
  const genericHttp = fakeHttp([
    ['https://generic.example.com', (call) => {
      assert.equal(call.method, 'POST');
      assert.equal(call.body, `name=${sources.urlEncode('庆余年')}&episode=${sources.urlEncode('第2集')}`);
      return [{ name: '庆余年 第2集', url: 'https://cdn.example.com/danmaku.xml' }];
    }],
  ]);
  const genericItems = await sources.searchCatalogViaEndpoint(genericHttp, 'https://generic.example.com', '庆余年', '第2集', 2);
  assert.equal(genericItems[0].url, 'https://cdn.example.com/danmaku.xml');
});

test('danmaku settings validate matching-source fields', () => {
  const settings = new SettingsStore(makeTempDir());
  const base = settings.get().danmaku;
  assert.equal(base.apiServers, '');
  assert.equal(base.fallbackServers, '');
  assert.equal(base.autoSearchAssociate, true);
  assert.equal(base.autoSearchTmdb, false);
  const next = settings.update({ danmaku: { apiServers: ' https://a.example.com ', fallbackServers: 'https://b.example.com', autoSearchAssociate: false, autoSearchTmdb: true } });
  assert.equal(next.danmaku.apiServers, 'https://a.example.com');
  assert.equal(next.danmaku.fallbackServers, 'https://b.example.com');
  assert.equal(next.danmaku.autoSearchAssociate, false);
  assert.equal(next.danmaku.autoSearchTmdb, true);
});

test('App auto danmaku uses Android default matching chain before node source endpoint', { timeout: 60000 }, async (t) => {
  const mediaDir = ensureSampleVideos();
  const manifest = await startManifestServer();
  manifest.serveMedia('/media/sample10-long.mp4', path.join(mediaDir, 'sample10-long.mp4'));
  const dataDir = makeTempDir();
  let providerPort = 0;
  const provider = http.createServer((req, res) => {
    const url = new URL(req.url, 'http://localhost');
    const send = (status, body, type = 'application/json') => {
      const buf = Buffer.from(typeof body === 'string' ? body : JSON.stringify(body));
      res.writeHead(status, { 'Content-Type': type, 'Content-Length': buf.length });
      res.end(buf);
    };
    if (url.pathname.endsWith('/api/v2/extcomment')) return send(200, { count: 0, comments: [] });
    if (url.pathname === '/fallback/' || url.pathname === '/fallback') return send(404, 'not found', 'text/plain');
    if (url.pathname.endsWith('/api/v2/search/anime')) return send(200, { animes: [{ animeId: 123, animeTitle: '测试影片一', source: 'mock' }] });
    if (url.pathname.endsWith('/api/v2/bangumi/123')) {
      return send(200, { bangumi: { animeTitle: '测试影片一', episodes: [{ episodeId: 'e1', episodeTitle: '第1集', episodeNumber: '1' }, { episodeId: 'e2', episodeTitle: '第2集', episodeNumber: '2' }] } });
    }
    if (url.pathname.endsWith('/api/v2/comment/e1')) return send(200, sampleXml(['安卓默认链弹幕']), 'application/xml; charset=utf-8');
    if (url.pathname.endsWith('/api/v2/comment/e2')) return send(200, sampleXml(['安卓默认链第2集']), 'application/xml; charset=utf-8');
    send(404, { error: 'not found' });
  });
  await new Promise((resolve) => provider.listen(0, '127.0.0.1', resolve));
  providerPort = provider.address().port;
  t.after(() => new Promise((resolve) => { try { provider.closeAllConnections && provider.closeAllConnections(); } catch (e) { /* ignore */ } provider.close(resolve); }));

  const realTransport = sources.createHttpTransport();
  const localBase = `http://127.0.0.1:${providerPort}`;
  const localOnlyTransport = {
    async call(call) {
      if (!String(call.url).startsWith(localBase)) throw new Error('测试环境禁止访问外部弹幕源');
      return realTransport.call(call);
    },
  };
  const app = new App({ dataDir, danmakuHttp: localOnlyTransport });
  app.updateSettings({
    mpv: { extraArgs: '--vo=null\n--ao=null' },
    party: { nickname: '测试用户' },
    danmaku: { apiServers: localBase, fallbackServers: `${localBase}/fallback`, autoSearchAssociate: false },
  });
  t.after(async () => {
    try { await app.stop(); } catch (e) { /* ignore */ }
    await manifest.close();
  });
  await app.addSource(manifest.url, true);
  writeSourceFixtureConfig(dataDir, { mediaUrl: `${manifest.mediaBase}/media/sample10-long.mp4`, mediaFile: path.join(mediaDir, 'sample10-long.mp4') });

  await app.play({ siteKey: 'nodejs_mock', vodId: 'v1', flag: '线路一', episodeName: '第1集', episodeIndex: 0 });
  const dm = await waitFor(() => {
    const st = app.getPlayerState();
    return st.danmaku.status === 'loaded' ? st : null;
  }, { timeout: 15000, label: 'android chain danmaku' });
  assert.equal(dm.danmaku.source, 'auto');
  assert.equal(dm.danmaku.count, 1);
  assert.match(dm.danmaku.provider, /目录:mock @127\.0\.0\.1:/);
  const assFiles = fs.readdirSync(path.join(app.dataDir, 'danmaku'));
  const ass = fs.readFileSync(path.join(app.dataDir, 'danmaku', assFiles[0]), 'utf8');
  assert.ok(ass.includes('安卓默认链弹幕'), 'ASS should contain chain danmaku text');
  await app.stopPlayback();
});

test('手动搜索弹幕走目录源：搜索作品 → 分集 → 直链加载', { timeout: 60000 }, async (t) => {
  const mediaDir = ensureSampleVideos();
  const manifest = await startManifestServer();
  manifest.serveMedia('/media/sample10-long.mp4', path.join(mediaDir, 'sample10-long.mp4'));
  const dataDir = makeTempDir();
  const provider = http.createServer((req, res) => {
    const url = new URL(req.url, 'http://localhost');
    const send = (status, body, type = 'application/json') => {
      const buf = Buffer.from(typeof body === 'string' ? body : JSON.stringify(body));
      res.writeHead(status, { 'Content-Type': type, 'Content-Length': buf.length });
      res.end(buf);
    };
    if (url.pathname.endsWith('/api/v2/search/anime')) return send(200, { animes: [{ animeId: 456, animeTitle: '来自深渊 测试作', source: 'mock目录' }] });
    if (url.pathname.endsWith('/api/v2/bangumi/456')) {
      return send(200, { bangumi: { animeTitle: '来自深渊 测试作', imageUrl: 'http://127.0.0.1/cover.jpg', episodes: [{ episodeId: 'ce1', episodeTitle: '第1集', episodeNumber: '1' }, { episodeId: 'ce2', episodeTitle: '第2集', episodeNumber: '2' }] } });
    }
    if (url.pathname.endsWith('/api/v2/comment/ce1')) return send(200, sampleXml(['手动目录弹幕第1集']), 'application/xml; charset=utf-8');
    if (url.pathname.endsWith('/api/v2/comment/ce2')) return send(200, sampleXml(['手动目录弹幕第2集']), 'application/xml; charset=utf-8');
    send(404, { error: 'not found' });
  });
  await new Promise((resolve) => provider.listen(0, '127.0.0.1', resolve));
  const providerPort = provider.address().port;
  t.after(() => new Promise((resolve) => { try { provider.closeAllConnections && provider.closeAllConnections(); } catch (e) { /* ignore */ } provider.close(resolve); }));

  const realTransport = sources.createHttpTransport();
  const localBase = `http://127.0.0.1:${providerPort}`;
  const localOnlyTransport = {
    async call(call) {
      if (!String(call.url).startsWith(localBase)) throw new Error('测试环境禁止访问外部弹幕源');
      return realTransport.call(call);
    },
  };
  const app = new App({ dataDir, danmakuHttp: localOnlyTransport });
  app.updateSettings({
    mpv: { extraArgs: '--vo=null\n--ao=null' },
    danmaku: { apiServers: localBase, fallbackServers: `${localBase}/fallback`, autoSearchAssociate: false },
  });
  t.after(async () => {
    try { await app.stop(); } catch (e) { /* ignore */ }
    await manifest.close();
  });
  await app.addSource(manifest.url, true);
  writeSourceFixtureConfig(dataDir, { mediaUrl: `${manifest.mediaBase}/media/sample10-long.mp4`, mediaFile: path.join(mediaDir, 'sample10-long.mp4') });
  await app.play({ siteKey: 'nodejs_mock', vodId: 'v1', flag: '线路一', episodeName: '第1集', episodeIndex: 0 });
  await waitFor(() => app.getPlayerState().status === 'playing', { timeout: 15000, label: 'playback' });

  // 1) 手动搜索：返回目录源作品（cat: 前缀 id）
  const search = await app.danmakuSearch('来自深渊 测试作');
  const work = (search.items || []).find((it) => String(it.id).startsWith('cat:') && it.name === '来自深渊 测试作');
  assert.ok(work, 'should list catalog work');
  assert.equal(work.source, 'mock目录');
  assert.ok(work.provider.includes(`127.0.0.1:${providerPort}`));

  // 2) 分集：来自搜索缓存，含直链 url
  const episodes = await app.danmakuEpisodes({ animeId: work.id });
  assert.equal(episodes.length, 2);
  assert.equal(episodes[0].key, 'cat:ce1');
  assert.equal(episodes[0].name, '第1集');
  assert.match(episodes[0].url, /\/api\/v2\/comment\/ce1/);

  // 3) 加载直链分集弹幕
  await app.danmakuManual({ episodeKey: episodes[0].key, episodes, keyword: '来自深渊 测试作', item: { id: work.id } });
  await waitFor(() => app.getPlayerState().danmaku.status === 'loaded', { timeout: 15000, label: 'manual load' });
  const st = app.getPlayerState().danmaku;
  assert.equal(st.count, 1);
  assert.match(st.provider, /目录:mock目录 @127\.0\.0\.1:/);
  const assFiles = fs.readdirSync(path.join(app.dataDir, 'danmaku'));
  const ass = fs.readFileSync(path.join(app.dataDir, 'danmaku', assFiles[0]), 'utf8');
  assert.ok(ass.includes('手动目录弹幕第1集'), 'ASS should contain manual catalog danmaku text');
  await app.stopPlayback();
});

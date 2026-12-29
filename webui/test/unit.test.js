'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { parseShellArgs, truncate, requestJson } = require('../src/util');
const {
  parseSourceUrl, scriptUrl, parseExt, normalizeConfig, normalizeApiPath, normalizeDanmakuUrl,
  rewriteForClient, rewriteForPlayer, publicSource, siteKind,
} = require('../src/source-manager');
const {
  parseEpisodes, splitPlayFlags, normalizeVod, normalizeHome, normalizeCategory, normalizeDetail,
  normalizePlay, normalizeHeader, cleanHtmlText, decodeEntities, looksLikeDirectMedia, normalizeFullWidth,
} = require('../src/spider');
const { parseDanmakuXml, xmlToAss, assTime, escapeAssText, colorToAss } = require('../src/danmaku');
const { buildMpvArgs } = require('../src/mpv');
const { SettingsStore, SourceStore, HistoryStore, KeepsStore, DanmakuMemoryStore, validateSettings, DEFAULT_SETTINGS } = require('../src/store');
const { sameEpisode, isValidRoomCode, normalizeRoomCode, normalizePlayback, normalizeRoom } = require('../src/party');
const { makeTempDir } = require('./helpers');

test('parseSourceUrl validates .js.md5 sources and extracts credentials', () => {
  const ok = parseSourceUrl('  https://example.com/cat/index.js.md5  ');
  assert.equal(ok.url, 'https://example.com/cat/index.js.md5');
  assert.equal(ok.auth, null);
  assert.match(ok.id, /^[a-f0-9]{16}$/);
  assert.equal(parseSourceUrl(ok.url).id, ok.id);

  const withAuth = parseSourceUrl('https://user:p%40ss@example.com/a/index.js.md5?x=1#frag');
  assert.equal(withAuth.url, 'https://example.com/a/index.js.md5?x=1');
  assert.deepEqual(withAuth.auth, { username: 'user', password: 'p@ss' });

  assert.throws(() => parseSourceUrl('https://example.com/cat/config.json'), /\.js\.md5/);
  assert.throws(() => parseSourceUrl('ftp://example.com/a.js.md5'), /http/);
  assert.throws(() => parseSourceUrl('not a url'), /有效/);
  assert.throws(() => parseSourceUrl(''), /请输入/);
  assert.equal(scriptUrl('https://example.com/cat/index.js.md5?x=1'), 'https://example.com/cat/index.js?x=1');
  assert.throws(() => scriptUrl('https://example.com/a.js'), /\.js\.md5/);
});

test('parseExt follows Android NodeSpider.parseExt semantics', () => {
  assert.equal(parseExt(null), null);
  assert.equal(parseExt(''), null);
  assert.equal(parseExt('   '), null);
  assert.deepEqual(parseExt('{"a":1}'), { a: 1 });
  assert.equal(parseExt('https://example.com/ext.txt'), 'https://example.com/ext.txt');
  assert.equal(parseExt('plain'), 'plain');
  assert.equal(parseExt(123), 123);
});

test('normalizeConfig maps sites, flags, kinds and danmaku url', () => {
  const raw = {
    danmuSearchUrl: 'http://127.0.0.1:1234/danmusearch',
    video: {
      danmuSearchUrl: 'http://127.0.0.1:1234/ignored',
      sites: [
        { key: 'nodejs_douban', name: '豆瓣', type: 3, api: 'http://127.0.0.1:1234/spider/douban/3', ext: '{"x":1}', searchable: 0, indexs: 1 },
        { key: 'nodejs_huya', name: '虎牙', api: '/spider/huya/3' },
        { key: 'nodejs_live2', name: '某个直播站' },
        { key: 'nodejs_少儿教育', name: '少儿|教育', api: '' },
        { key: 'nodejs_off', name: '关闭', enable: false, hide: 1, quickSearch: 0, filterable: 0 },
        { key: '', name: '无 key 应跳过' },
        { key: 'nodejs_douban', name: '重复 key 应跳过' },
      ],
    },
  };
  const out = normalizeConfig(raw, 18999);
  assert.equal(out.sites.length, 5);
  const [douban, huya, live2, edu, off] = out.sites;
  assert.equal(douban.api, '/spider/douban/3');
  assert.equal(douban.searchable, 0);
  assert.equal(douban.indexs, 1);
  assert.equal(douban.ext, '{"x":1}');
  assert.equal(douban.kind, 'vod');
  assert.equal(huya.kind, 'live');
  assert.equal(live2.kind, 'live');
  assert.equal(live2.api, '/spider/live2/3');
  assert.equal(edu.api, '/spider/' + encodeURIComponent('少儿教育') + '/3');
  assert.equal(edu.kind, 'vod');
  assert.equal(off.enabled, 0);
  assert.equal(off.hide, 1);
  assert.equal(off.quickSearch, 0);
  assert.equal(off.filterable, 0);
  assert.equal(out.danmakuUrl, 'http://127.0.0.1:18999/danmusearch');
  assert.equal(normalizeDanmakuUrl('/danmusearch', 18888), 'http://127.0.0.1:18888/danmusearch');
  assert.equal(normalizeDanmakuUrl('https://dm.example.com/api', 18888), 'https://dm.example.com/api');
  assert.equal(normalizeApiPath('', 'nodejs_abc'), '/spider/abc/3');
  assert.equal(siteKind('nodejs_huya', 'x'), 'live');
  assert.equal(siteKind('nodejs_x', 'xxx直播'), 'live');
  assert.equal(normalizeConfig({ video: { sites: [] } }, 1).sites.length, 0);
  assert.throws(() => normalizeConfig(null, 1), /格式无效/);
});

test('loopback URL rewriting for browser and player', () => {
  const url = 'http://127.0.0.1:19001/imageProxy?url=https%3A%2F%2Fa.jpg&cache=1';
  assert.equal(rewriteForClient(url, 19001), '/imageProxy?url=https%3A%2F%2Fa.jpg&cache=1');
  assert.equal(rewriteForClient('http://localhost:19001/website', 19001), '/website');
  assert.equal(rewriteForClient('http://127.0.0.1:19002/x', 19001), 'http://127.0.0.1:19002/x');
  assert.equal(rewriteForClient('https://cdn.example.com/x', 19001), 'https://cdn.example.com/x');
  assert.equal(rewriteForClient(url, 0), url);
  assert.equal(rewriteForPlayer('http://localhost:5555/spider/a/3/proxy/flv?rid=1', 19001), 'http://127.0.0.1:19001/spider/a/3/proxy/flv?rid=1');
  assert.equal(rewriteForPlayer('http://127.0.0.1:19001/x?y=1', 19001), 'http://127.0.0.1:19001/x?y=1');
  assert.equal(rewriteForPlayer('https://cdn.example.com/a.m3u8', 19001), 'https://cdn.example.com/a.m3u8');
  assert.equal(rewriteForPlayer('not a url', 19001), 'not a url');
});

test('parseEpisodes and splitPlayFlags handle full-width chars and empty groups', () => {
  const eps = parseEpisodes('第1集$ep1#第2集$ep2$extra#无分隔#');
  assert.deepEqual(eps.map((e) => e.name), ['第1集', '第2集', '第3集']);
  assert.deepEqual(eps.map((e) => e.id), ['ep1', 'ep2$extra', '无分隔']);
  assert.deepEqual(parseEpisodes(''), []);
  assert.deepEqual(parseEpisodes('#'), []);

  const flags = splitPlayFlags('线路一＄＄＄线路二$$$空线路', '第1集$a1＃第2集$a2$$$第1集$b1$$$');
  assert.equal(flags.length, 2);
  assert.equal(flags[0].name, '线路一');
  assert.deepEqual(flags[0].episodes, [{ name: '第1集', id: 'a1' }, { name: '第2集', id: 'a2' }]);
  assert.equal(flags[1].name, '线路二');
  assert.deepEqual(flags[1].episodes, [{ name: '第1集', id: 'b1' }]);

  const noNames = splitPlayFlags('', 'x$1');
  assert.equal(noNames[0].name, '线路1');
  assert.equal(normalizeFullWidth('A＆B＝C＄D＃E'), 'A&B=C$D#E');
  assert.deepEqual(splitPlayFlags('only', '整部$id'), [{ name: 'only', episodes: [{ name: '整部', id: 'id' }] }]);
});

test('normalizeVod / home / category / detail / play', () => {
  const port = 19001;
  const vod = normalizeVod({
    vod_id: 7, vod_name: '片', vod_pic: `http://127.0.0.1:${port}/imageProxy?url=x`, vod_content: '<p>简介<br>第二行&nbsp;完</p>',
    vod_remarks: 'HD', vod_year: 2024,
  }, port);
  assert.equal(vod.vod_id, '7');
  assert.equal(vod.vod_pic, '/imageProxy?url=x');
  assert.equal(vod.vod_pic_raw, `http://127.0.0.1:${port}/imageProxy?url=x`);
  assert.equal(vod.vod_content, '简介\n第二行 完');
  assert.equal(vod.vod_year, '2024');
  assert.equal(cleanHtmlText('<div>A</div><div>B</div>'), 'A\nB');
  assert.equal(decodeEntities('&amp;&#39;&#x4e2d;'), "&'中");
  assert.equal(normalizeVod(null, port), null);

  const home = normalizeHome({
    class: [{ type_id: 1, type_name: '电影' }, { type_name: '缺少 id' }, { type_id: 2, type_name: '剧集', type_flag: '1' }],
    filters: { 1: [{ key: 'area', name: '地区', value: [{ n: '全部', v: '' }] }] },
    list: [{ vod_id: 'a', vod_name: 'A', vod_pic: `http://127.0.0.1:${port}/p?x=1` }],
  }, port);
  assert.deepEqual(home.classes, [{ id: '1', name: '电影', flag: '' }, { id: '2', name: '剧集', flag: '1' }]);
  assert.equal(home.filters[1][0].key, 'area');
  assert.equal(home.list[0].vod_pic, '/p?x=1');
  assert.deepEqual(normalizeHome(null, port).classes, []);

  const cat = normalizeCategory({ page: '2', pagecount: '18', total: '40', list: [] }, port);
  assert.deepEqual(cat, { page: 2, pagecount: 18, limit: 0, total: 40, list: [] });

  const detail = normalizeDetail({
    list: [{
      vod_id: 'v1', vod_name: '影片', vod_play_from: 'A$$$B', vod_play_url: '1$a1#2$a2$$$1$b1',
      vod_pic: 'http://127.0.0.1:' + port + '/imageProxy?url=p',
    }],
  }, port);
  assert.equal(detail.vod.vod_name, '影片');
  assert.equal(detail.flags.length, 2);
  assert.equal(detail.flags[1].episodes[0].id, 'b1');
  assert.throws(() => normalizeDetail({ list: [] }, port), /未获取到影片详情/);
  assert.throws(() => normalizeDetail(null, port), /格式无效/);

  const play = normalizePlay({
    parse: 0,
    url: `http://127.0.0.1:${port}/spider/a/3/proxy/flv?rid=1`,
    header: { 'User-Agent': 'UA/1', Referer: 'https://ref' },
    format: 'video/x-flv',
    extra: { nodanmu: true },
    subs: [{ name: '中字', lang: 'zh', url: 'http://localhost:123/proxy/sub.srt' }, { name: 'bad' }],
  }, port);
  assert.equal(play.url, `http://127.0.0.1:${port}/spider/a/3/proxy/flv?rid=1`);
  assert.equal(play.header['User-Agent'], 'UA/1');
  assert.equal(play.subs.length, 1);
  assert.equal(play.subs[0].url, `http://127.0.0.1:${port}/proxy/sub.srt`);
  assert.equal(play.extra.nodanmu, true);
  assert.equal(play.parse, 0);

  const playWithSiteHeader = normalizePlay({ url: 'https://x/y.m3u8' }, port, { siteHeader: { Referer: 'https://site' } });
  assert.equal(playWithSiteHeader.header.Referer, 'https://site');

  assert.throws(() => normalizePlay({ parse: 0, url: '', msg: '请先登录' }, port), /请先登录/);
  assert.throws(() => normalizePlay({ parse: 0, url: '' }, port), /播放地址为空/);
  assert.equal(normalizeHeader('{"A":"B"}').A, 'B');
  assert.equal(normalizeHeader({ 'X': 1, 'Y': null }).X, '1');
  assert.equal(looksLikeDirectMedia('https://x/a.m3u8?token=1'), true);
  assert.equal(looksLikeDirectMedia('https://x/page.html'), false);
  assert.equal(looksLikeDirectMedia('/spider/a/3/proxy/flv?rid=1'), true);
});

test('parseDanmakuXml and xmlToAss produce libass lines with proper escaping', () => {
  const xml = '<?xml version="1.0"?><i>'
    + '<d p="1.5,1,25,16777215,1700000000,0,0,1">滚动 &amp; &lt;一&gt;</d>'
    + '<d p="2,5,30,16711680,0,0,0,2">顶部{花括号}\\反斜杠</d>'
    + '<d p="3,4,25,255,0,0,0,3"><![CDATA[底部]]></d>'
    + '<d p="4,7,25,16777215,0,0,0,4">高级忽略</d>'
    + '<d p="5,1,25,16777215,0,0,0,5">   </d>'
    + '<d p="bad,1,25,16777215,0,0,0,6">无效时间</d>'
    + '<d p="6,6,25,0,0,0,0,7">逆向</d>'
    + '</i>';
  const items = parseDanmakuXml(xml);
  assert.equal(items.length, 4);
  assert.equal(items[0].text, '滚动 & <一>');
  assert.equal(items[1].time, 2);
  assert.equal(items[1].text, '顶部{花括号}\\反斜杠');

  const result = xmlToAss(xml, { size: 1, opacity: 0.9 });
  assert.equal(result.count, 4);
  assert.equal(result.total, 4);
  assert.match(result.ass, /\[Script Info\]/);
  assert.match(result.ass, /PlayResX: 1920/);
  const dialogues = result.ass.split('\n').filter((line) => line.startsWith('Dialogue:'));
  assert.equal(dialogues.length, 4);
  assert.ok(dialogues.some((line) => line.includes('\\move(1920,') && line.includes('滚动 & <一>')));
  assert.ok(dialogues.some((line) => line.includes('\\an8\\pos(960,') && line.includes('顶部｛花括号｝＼反斜杠')));
  assert.ok(dialogues.some((line) => line.includes('\\an2\\pos(960,')));
  assert.ok(dialogues.some((line) => line.includes('\\move(-')));
  assert.ok(!result.ass.includes('高级忽略'));
  assert.equal(escapeAssText('a{b}\\c\n'), 'a｛b｝＼c');
  assert.equal(colorToAss(255), '&H00FF0000&');
  assert.equal(colorToAss(16711680), '&H000000FF&'); // red -> BGR 0x0000FF
  assert.equal(colorToAss(0xff0000), '&H000000FF&');
  assert.equal(colorToAss(0x00ff00), '&H0000FF00&');
  assert.equal(colorToAss(0x0000ff), '&H00FF0000&');
  assert.equal(assTime(3661.239), '1:01:01.23');
  assert.equal(assTime(0), '0:00:00.00');
  const empty = xmlToAss('<i></i>', {});
  assert.equal(empty.count, 0);
  const capped = xmlToAss(xml, { maxCount: 100 });
  assert.equal(capped.count, 4);
  // Many comments: lane limits should skip extras instead of crashing.
  let many = '<i>';
  for (let i = 0; i < 500; i++) many += `<d p="${i * 0.01},1,25,16777215,0,0,0,${i}">弹幕${i}</d>`;
  many += '</i>';
  const dense = xmlToAss(many, { size: 1.5 });
  assert.ok(dense.count > 5 && dense.count <= 500);
  assert.ok(dense.skipped > 0);
});

test('buildMpvArgs maps Linux 10-bit related settings', () => {
  const defaults = buildMpvArgs(DEFAULT_SETTINGS.mpv, '/tmp/x.sock');
  assert.ok(defaults.includes('--no-config'));
  assert.ok(defaults.includes('--idle=yes'));
  assert.ok(defaults.includes('--input-ipc-server=/tmp/x.sock'));
  assert.ok(defaults.includes('--hwdec=auto-safe'));
  // 外挂字幕作为主字幕时弹幕会进入副字幕轨，必须保留 ASS 原始样式（默认 strip 会剥掉颜色/移动标签）。
  assert.ok(defaults.includes('--secondary-sub-ass-override=no'));
  assert.ok(!defaults.some((a) => a.startsWith('--vo=')));
  assert.ok(!defaults.some((a) => a.startsWith('--gpu-api=')));
  assert.ok(!defaults.some((a) => a.startsWith('--tone-mapping=')));

  const custom = buildMpvArgs({
    path: 'mpv', hwdec: 'nvdec', vo: 'gpu-next', gpuApi: 'vulkan', toneMapping: 'bt.2390',
    extraArgs: '--vo=null\n--ao=null\n--title="hello world"',
  }, '/tmp/y.sock');
  assert.ok(custom.includes('--hwdec=nvdec'));
  assert.ok(custom.includes('--vo=gpu-next'));
  assert.ok(custom.includes('--vo=null'));
  assert.ok(custom.includes('--gpu-api=vulkan'));
  assert.ok(custom.includes('--tone-mapping=bt.2390'));
  assert.ok(custom.includes('--ao=null'));
  assert.ok(custom.some((arg) => arg.includes('hello world')));
  assert.deepEqual(parseShellArgs(" -a 'b c' \"d\\\"e\" "), ['-a', 'b c', 'd"e']);
});

test('stores persist and validate settings/history/keeps/source/danmaku memory', () => {
  const dir = makeTempDir();
  const settings = new SettingsStore(dir);
  assert.equal(settings.get().mpv.hwdec, 'auto-safe');
  assert.equal(settings.get().mpv.vo, 'auto');
  assert.ok(settings.get().party.deviceId.length > 8);
  const updated = settings.update({ mpv: { hwdec: 'nvdec', vo: 'gpu-next' }, danmaku: { size: 99, opacity: -5 }, party: { nickname: ' 小明 ', serverUrl: 'http://127.0.0.1:8090/' } });
  assert.equal(updated.mpv.hwdec, 'nvdec');
  assert.equal(updated.mpv.vo, 'gpu-next');
  assert.equal(updated.danmaku.size, 2);
  assert.equal(updated.danmaku.opacity, 0.2);
  assert.equal(updated.party.nickname, '小明');
  assert.equal(updated.party.serverUrl, 'http://127.0.0.1:8090');
  assert.throws(() => settings.update({ mpv: { hwdec: 'bogus' } }), /硬解/);
  assert.throws(() => settings.update({ party: { serverUrl: 'ftp://x' } }), /http/);
  const reloaded = new SettingsStore(dir);
  assert.equal(reloaded.get().mpv.hwdec, 'nvdec');
  assert.equal(reloaded.get().party.nickname, '小明');
  assert.equal(reloaded.get().playback.autoFullscreen, false);
  const validated = validateSettings({ playback: { autoNext: false, autoFullscreen: true } }, reloaded.get());
  assert.equal(validated.playback.autoNext, false);
  assert.equal(validated.playback.autoFullscreen, true);
  assert.equal(validateSettings({ playback: { autoFullscreen: 0 } }, reloaded.get()).playback.autoFullscreen, false);
  assert.equal(settings.get().playback.externalMpv, true);
  assert.equal(validateSettings({ playback: { externalMpv: false } }, reloaded.get()).playback.externalMpv, false);
  assert.equal(validateSettings({ playback: { externalMpv: 1 } }, reloaded.get()).playback.externalMpv, true);

  // ui.theme
  assert.equal(settings.get().ui.theme, 'system');
  assert.equal(settings.update({ ui: { theme: 'light' } }).ui.theme, 'light');
  assert.equal(settings.update({ ui: { theme: '' } }).ui.theme, 'system');
  assert.throws(() => settings.update({ ui: { theme: 'blue' } }), /界面主题/);

  const sources = new SourceStore(dir);
  sources.add({ id: 'a', url: 'https://e/a.js.md5', name: 'a' });
  sources.add({ id: 'a', url: 'https://e/a.js.md5', name: 'dup' });
  sources.add({ id: 'b', url: 'https://e/b.js.md5', name: 'b' });
  assert.equal(sources.list().length, 2);
  sources.setActive('b');
  assert.equal(new SourceStore(dir).activeId, 'b');
  sources.remove('b');
  assert.equal(new SourceStore(dir).activeId, '');

  const history = new HistoryStore(dir);
  history.upsert({ id: 's|1', siteKey: 's', vodId: '1', vodName: 'A', positionMs: 100 });
  history.upsert({ id: 's|1', positionMs: 200 });
  assert.equal(history.list().length, 1);
  assert.equal(history.list()[0].positionMs, 200);
  assert.equal(history.list()[0].vodName, 'A');
  history.upsert({ id: 's|2', positionMs: 1 });
  assert.equal(history.list()[0].id, 's|2');
  history.remove('s|2');
  assert.equal(history.list().length, 1);
  history.clear();
  assert.equal(new HistoryStore(dir).list().length, 0);

  const keeps = new KeepsStore(dir);
  assert.equal(keeps.toggle({ id: 's|1', vodName: 'A' }), true);
  assert.equal(keeps.has('s|1'), true);
  assert.equal(keeps.toggle({ id: 's|1', vodName: 'A' }), false);
  keeps.add({ id: 's|2', vodName: 'B' });
  assert.equal(new KeepsStore(dir).list().length, 1);

  const dm = new DanmakuMemoryStore(dir);
  dm.set('s|1|flag', { keyword: 'kw', selected: { 0: 'ep1' }, episodes: [] });
  assert.equal(new DanmakuMemoryStore(dir).get('s|1|flag').selected[0], 'ep1');
  dm.remove('s|1|flag');
  assert.equal(dm.get('s|1|flag'), null);
  assert.equal(publicSource({ id: 'x', url: 'https://e/a.js.md5', auth: { username: 'u' }, name: 'n' }).hasAuth, true);
  assert.equal(truncate('abcdef', 4), 'abc…');
});

test('party protocol helpers mirror Android semantics', () => {
  assert.equal(normalizeRoomCode(' abj234 '), 'ABJ234');
  assert.equal(isValidRoomCode('ABC234'), true);
  assert.equal(isValidRoomCode('ABI234'), false);
  assert.equal(isValidRoomCode('ABO234'), false);
  assert.equal(isValidRoomCode('ABC23'), false);
  assert.equal(isValidRoomCode('abc234'), true);

  const local = { siteKey: 's', vodId: 'v', flag: '线路一', episodeName: '第1集', episodeIndex: 0 };
  assert.equal(sameEpisode(local, { siteKey: 's', vodId: 'v', flag: '线路一', episodeName: '第1集', episodeIndex: 0 }), true);
  assert.equal(sameEpisode(local, { siteKey: 's', vodId: 'v', flag: '线路一', episodeName: '第2集', episodeIndex: 1 }), false);
  assert.equal(sameEpisode(local, { siteKey: 's', vodId: 'v', flag: '线路一', episodeName: '', episodeIndex: 0 }), true);
  assert.equal(sameEpisode(local, { siteKey: 's', vodId: 'v', flag: '线路二', episodeName: '第1集', episodeIndex: 0 }), false);
  assert.equal(sameEpisode({ siteKey: '__direct__', url: 'https://x/a.mp4' }, { url: 'https://x/a.mp4' }), true);
  assert.equal(sameEpisode({ siteKey: '__direct__', url: 'https://x/a.mp4' }, { url: 'https://x/b.mp4' }), false);

  const p = normalizePlayback({ positionMs: -5, playing: 1, idle: 0, speed: 99, updatedAt: 123 });
  assert.equal(p.positionMs, 0);
  assert.equal(p.playing, true);
  assert.equal(p.idle, false);
  assert.equal(p.speed, 1);
  assert.equal(p.updatedAt, 123);
  const room = normalizeRoom({ code: 'ABC234', hostId: 'h', controllerId: 'h', sequence: '5', mediaEpoch: '2', playback: { playing: true, speed: 1 } });
  assert.equal(room.sequence, 5);
  assert.equal(room.mediaEpoch, 2);
  assert.equal(room.playback.playing, true);
});

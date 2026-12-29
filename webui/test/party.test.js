'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const { App } = require('../src/app');
const {
  makeTempDir, startManifestServer, ensureSampleVideos, writeSourceFixtureConfig, waitFor, startWatchpartyServer,
} = require('./helpers');

async function setupParty(t) {
  const mediaDir = ensureSampleVideos();
  const manifest = await startManifestServer();
  manifest.serveMedia('/media/sample10-long.mp4', path.join(mediaDir, 'sample10-long.mp4'));
  const wp = await startWatchpartyServer();
  const makeApp = async (nickname) => {
    const dataDir = makeTempDir();
    const app = new App({ dataDir });
    app.updateSettings({ mpv: { extraArgs: '--vo=null\n--ao=null' }, party: { nickname } });
    await app.addSource(manifest.url, true);
    writeSourceFixtureConfig(dataDir, {
      mediaUrl: `${manifest.mediaBase}/media/sample10-long.mp4`,
      mediaFile: path.join(mediaDir, 'sample10-long.mp4'),
    });
    return app;
  };
  const host = await makeApp('房主');
  const guest = await makeApp('观众');
  t.after(async () => {
    try { await host.stop(); } catch (e) { /* ignore */ }
    try { await guest.stop(); } catch (e) { /* ignore */ }
    await manifest.close();
    await wp.stop();
  });
  return { host, guest, wp, manifest };
}

test('一起看: create/join, local resolution, chat, sync controls, authority, idle and close', { timeout: 120000 }, async (t) => {
  const { host, guest, wp } = await setupParty(t);

  // Host starts playback first
  await host.play({ siteKey: 'nodejs_mock', vodId: 'v1', flag: '线路一', episodeName: '第1集', episodeIndex: 0 });
  assert.equal(host.getPlayerState().status, 'playing');

  // Wrong create key gives a readable error
  await assert.rejects(
    () => host.partyCreate({ serverUrl: wp.serverUrl, createKey: 'wrong', nickname: '房主', roomCode: 'ABC234' }),
    (error) => /建房口令/.test(error.message),
  );

  const created = await host.partyCreate({ serverUrl: wp.serverUrl, createKey: 'testkey', nickname: '房主', roomCode: 'abc234' });
  assert.equal(created.joined, true);
  assert.equal(created.roomCode, 'ABC234');
  assert.equal(created.isHost, true);
  assert.equal(created.canControl, true);
  assert.equal(created.isController, true);
  assert.equal(created.playback.media.siteKey, 'nodejs_mock');
  assert.equal(created.playback.media.vodId, 'v1');
  assert.equal(created.playback.media.flag, '线路一');
  assert.equal(created.playback.media.episodeName, '第1集');
  assert.equal(created.playback.playing, true);

  // Invalid code / missing nickname validations
  await assert.rejects(() => guest.partyJoin({ serverUrl: wp.serverUrl, roomCode: 'AB', nickname: '观众' }), /6 位/);
  guest.updateSettings({ party: { nickname: '' } });
  await assert.rejects(() => guest.partyJoin({ serverUrl: wp.serverUrl, roomCode: 'ABC234', nickname: '' }), /昵称/);
  await assert.rejects(() => guest.partyJoin({ serverUrl: wp.serverUrl, roomCode: 'ZZZZZZ', nickname: '观众' }), /房间不存在|不存在/);

  const joined = await guest.partyJoin({ serverUrl: wp.serverUrl, roomCode: 'abc234', nickname: '观众' });
  assert.equal(joined.joined, true);
  assert.equal(joined.roomCode, 'ABC234');
  assert.equal(joined.isHost, false);
  assert.equal(joined.canControl, false);
  assert.equal(joined.playback.playing, true);

  // Guest resolves the media from its own source and follows the host's playback
  const guestStarted = await waitFor(() => {
    const st = guest.getPlayerState();
    if (st.status === 'playing' && st.media && st.media.vodId === 'v1' && st.media.episodeName === '第1集') return st;
    return null;
  }, { timeout: 15000, label: 'guest loads shared media' });
  assert.match(guestStarted.video.pixelFormat, /yuv420p10|p010/);
  assert.equal(guestStarted.media.flag, '线路一');
  const hostPos = host.getPlayerState().positionMs;
  const guestPos = guest.getPlayerState().positionMs;
  assert.ok(Math.abs(hostPos - guestPos) < 3000, `positions should be close: host=${hostPos} guest=${guestPos}`);

  await waitFor(() => host.party.getState().participants.length === 2 && guest.party.getState().participants.length === 2, { timeout: 8000, label: 'participants' });
  await waitFor(() => host.party.getState().wsConnected && guest.party.getState().wsConnected, { timeout: 8000, label: 'websocket connected' });

  // Chat both ways
  await host.party.chat('大家好');
  await waitFor(() => guest.party.getState().messages.some((m) => m.text === '大家好' && m.nickname === '房主'), { timeout: 6000, label: 'guest receives chat' });
  await guest.party.chat('收到');
  await waitFor(() => host.party.getState().messages.some((m) => m.text === '收到' && m.nickname === '观众'), { timeout: 6000, label: 'host receives chat' });
  assert.equal(host.party.getState().messages.filter((m) => m.text === '收到').length, 1, 'chat messages must be deduplicated');

  // Guest cannot control locally before being granted
  await assert.rejects(() => guest.control('pause'), /跟随房间同步/);
  await assert.rejects(() => guest.play({ siteKey: 'nodejs_mock', vodId: 'v2', flag: '默认', episodeName: '正片', episodeIndex: 0 }), /跟随房间同步/);

  // Host pause/resume propagates
  await host.control('pause');
  await waitFor(() => guest.party.getState().playback.playing === false && guest.getPlayerState().paused === true, { timeout: 8000, label: 'guest pauses' });
  await host.control('resume');
  await waitFor(() => guest.party.getState().playback.playing === true && guest.getPlayerState().status === 'playing', { timeout: 8000, label: 'guest resumes' });

  // Host seek propagates
  await host.control('seek', { positionMs: 5000 });
  await waitFor(() => guest.getPlayerState().positionMs >= 4300 && guest.party.getState().playback.positionMs === 5000, { timeout: 8000, label: 'guest seeks with host' });

  // Host pauses again and grants control to the guest
  await host.control('pause');
  await waitFor(() => guest.getPlayerState().paused === true, { timeout: 8000, label: 'guest paused before grant' });
  const guestId = guest.party.getState().participantId;
  await host.party.setControl(guestId, true);
  await waitFor(() => guest.party.getState().canControl === true, { timeout: 8000, label: 'guest canControl' });
  assert.equal(host.party.getState().isController, true);

  // Guest now resumes → becomes the active controller, host follows
  await guest.control('resume');
  await waitFor(() => guest.party.getState().isController === true && guest.party.getState().playback.playing === true, { timeout: 8000, label: 'guest becomes controller' });
  await waitFor(() => host.getPlayerState().status === 'playing' && host.party.getState().playback.playing === true, { timeout: 8000, label: 'host follows guest resume' });
  assert.equal(host.party.getState().controllerId, guestId);

  // Guest pauses → host follows
  await guest.control('pause');
  await waitFor(() => host.getPlayerState().paused === true && host.party.getState().playback.playing === false, { timeout: 8000, label: 'host follows guest pause' });
  // Guest seeks while paused → host seeks
  await guest.control('seek', { positionMs: 8000 });
  await waitFor(() => Math.abs(host.getPlayerState().positionMs - 8000) < 400, { timeout: 8000, label: 'host follows guest seek' });
  // Guest resumes and switches to next episode → host follows CHANGE_EPISODE
  await guest.control('resume');
  await waitFor(() => host.getPlayerState().status === 'playing', { timeout: 8000, label: 'host resumes after guest' });
  await guest.control('next');
  await waitFor(() => {
    const hs = host.getPlayerState();
    const gs = guest.getPlayerState();
    return gs.media && gs.media.episodeIndex === 1 && gs.status === 'playing'
      && hs.media && hs.media.episodeIndex === 1 && hs.status === 'playing';
  }, { timeout: 15000, label: 'both switch to episode 2' });
  assert.equal(host.getPlayerState().media.episodeName, '第2集');
  assert.equal(guest.getPlayerState().media.episodeName, '第2集');
  assert.equal(host.party.getState().playback.media.episodeName, '第2集');
  assert.equal(host.party.getState().playback.media.episodeIndex, 1);

  // Transfer active controller back to host
  const hostId = host.party.getState().participantId;
  await host.party.transferControl(hostId);
  await waitFor(() => host.party.getState().isController === true && guest.party.getState().isController === false, { timeout: 8000, label: 'controller transfer' });

  // Host stops playback → room idle → guest stops local playback and clears current media
  await host.stopPlayback();
  await waitFor(() => {
    const ps = guest.party.getState();
    return ps.playback && ps.playback.idle === true && guest.getPlayerState().status === 'idle';
  }, { timeout: 10000, label: 'guest idles after host stop' });
  assert.equal(guest.current, null);
  assert.equal(host.party.getState().playback.idle, true);

  // Host closes the room → guest is notified and leaves
  await host.partyClose();
  await waitFor(() => guest.party.getState().joined === false, { timeout: 10000, label: 'guest room closed' });
  assert.equal(host.party.getState().joined, false);
  assert.match(guest.party.getState().closedReason, /关闭/);
});

test('一起看: URL 直连房间与一起看校验', { timeout: 60000 }, async (t) => {
  const { host, wp, manifest, guest } = await setupParty(t);
  // openUrl while not in room works
  const directUrl = `${manifest.mediaBase}/media/sample10-long.mp4`;
  await host.openUrl({ url: directUrl, title: '直连影片' });
  assert.equal(host.getPlayerState().status, 'playing');

  const created = await host.partyCreate({ serverUrl: wp.serverUrl, createKey: 'testkey', nickname: '房主', shareSources: false });
  assert.equal(created.joined, true);
  assert.equal(created.playback.media.url, directUrl);
  assert.equal(created.playback.media.title, '直连影片');
  assert.equal(created.sourceBundle, null);

  const joined = await guest.partyJoin({ serverUrl: wp.serverUrl, roomCode: created.roomCode, nickname: '观众' });
  assert.equal(joined.joined, true);
  const guestState = await waitFor(() => {
    const st = guest.getPlayerState();
    if (st.status === 'playing' && st.url === directUrl) return st;
    return null;
  }, { timeout: 15000, label: 'guest plays direct url' });
  assert.equal(guestState.media.siteKey, '__direct__');
  assert.equal(guestState.media.vodName, '直连影片');

  // Local file can't be shared
  await host.stopPlayback();
  await waitFor(() => guest.getPlayerState().status === 'idle', { timeout: 8000, label: 'guest idle again' });
  await assert.rejects(() => host.openUrl({ url: '/tmp/does-not-matter.mp4' }), /绝对文件路径/);
  await host.partyClose();
  await assert.rejects(() => host.partyClose(), /尚未加入|只有房主/);
});

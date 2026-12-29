package store

import (
	"context"
	"database/sql"
	"fmt"
	"path/filepath"
	"testing"
	"time"

	"picktv/watchparty-server/internal/model"
)

func testStore(t *testing.T) *Store {
	t.Helper()
	s, err := Open(filepath.Join(t.TempDir(), "test.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = s.Close() })
	return s
}

func TestMessageRetentionAndCascade(t *testing.T) {
	s := testStore(t)
	ctx := context.Background()
	now := time.Now().UnixMilli()
	room := model.Room{Code: "ABC234", LiveKitRoom: "wp_test", HostID: "p1", ControllerID: "p1", Sequence: 1, MediaEpoch: 1, Playback: model.PlaybackState{Speed: 1}, CreatedAt: now, ExpiresAt: now + 600000}
	p := model.Participant{ID: "p1", RoomCode: room.Code, DeviceID: "device-123", Nickname: "Host", JoinedAt: now, LastSeenAt: now, Active: true}
	if err := s.CreateRoom(ctx, room, p); err != nil {
		t.Fatal(err)
	}
	for i := 0; i < model.MaxMessages+5; i++ {
		m := model.ChatMessage{ID: fmt.Sprintf("m%03d", i), RoomCode: room.Code, ParticipantID: p.ID, Nickname: p.Nickname, Text: "x", CreatedAt: now + int64(i)}
		if err := s.AddMessage(ctx, m); err != nil {
			t.Fatal(err)
		}
	}
	messages, err := s.Messages(ctx, room.Code)
	if err != nil {
		t.Fatal(err)
	}
	if len(messages) != model.MaxMessages {
		t.Fatalf("got %d messages", len(messages))
	}
	if messages[0].ID != "m005" {
		t.Fatalf("oldest retained is %s", messages[0].ID)
	}
	if err = s.DeleteRoom(ctx, room.Code); err != nil {
		t.Fatal(err)
	}
}

func TestReconcileEmpty(t *testing.T) {
	s := testStore(t)
	ctx := context.Background()
	now := int64(1000)
	room := model.Room{Code: "ABC234", LiveKitRoom: "wp_test", HostID: "p1", ControllerID: "p1", Sequence: 1, MediaEpoch: 1, Playback: model.PlaybackState{Speed: 1}, CreatedAt: now, ExpiresAt: now + 10000}
	p := model.Participant{ID: "p1", RoomCode: room.Code, DeviceID: "device-123", Nickname: "Host", JoinedAt: now, LastSeenAt: now, Active: true}
	if err := s.CreateRoom(ctx, room, p); err != nil {
		t.Fatal(err)
	}
	_ = s.SetParticipantActive(ctx, room.Code, p.ID, false, now)
	room, err := s.ReconcileEmpty(ctx, room.Code, now, 10*time.Minute)
	if err != nil {
		t.Fatal(err)
	}
	if room.EmptySince != now || room.ExpiresAt != now+int64(10*time.Minute/time.Millisecond) {
		t.Fatalf("unexpected expiry %#v", room)
	}
}

func TestPlaybackIdleTransitions(t *testing.T) {
	s := testStore(t)
	ctx := context.Background()
	now := int64(1_700_000_000_000)
	room := model.Room{Code: "ABC234", LiveKitRoom: "wp_idle", HostID: "p1", ControllerID: "p1", Sequence: 1, MediaEpoch: 1,
		Playback: model.PlaybackState{Speed: 1, Playing: false, UpdatedAt: now}, CreatedAt: now, ExpiresAt: now + 600000}
	p := model.Participant{ID: "p1", RoomCode: room.Code, DeviceID: "device-123", Nickname: "Host", JoinedAt: now, LastSeenAt: now, Active: true}
	if err := s.CreateRoom(ctx, room, p); err != nil {
		t.Fatal(err)
	}
	stored, err := s.Room(ctx, room.Code)
	if err != nil || stored.PlaybackIdleSince != now {
		t.Fatalf("paused room idle start = %d, err=%v", stored.PlaybackIdleSince, err)
	}
	playingAt := now + 1000
	stored, _, err = s.ApplyPlayback(ctx, room.Code, p.ID, model.PlaybackState{Speed: 1, Playing: true, UpdatedAt: playingAt}, false, true)
	if err != nil || stored.PlaybackIdleSince != 0 {
		t.Fatalf("play did not clear idle timer: %#v, %v", stored, err)
	}
	pausedAt := now + 2000
	stored, _, err = s.ApplyPlayback(ctx, room.Code, p.ID, model.PlaybackState{Speed: 1, Playing: false, UpdatedAt: pausedAt}, false, true)
	if err != nil || stored.PlaybackIdleSince != pausedAt {
		t.Fatalf("pause did not start idle timer: %#v, %v", stored, err)
	}
	stored, _, err = s.ApplyPlayback(ctx, room.Code, p.ID, model.PlaybackState{Speed: 1, Playing: false, PositionMs: 5000, UpdatedAt: now + 9000}, false, true)
	if err != nil || stored.PlaybackIdleSince != pausedAt {
		t.Fatalf("paused command reset idle timer: %#v, %v", stored, err)
	}
}

func TestPlayingRoomDoesNotStartIdleTimer(t *testing.T) {
	s := testStore(t)
	ctx := context.Background()
	now := int64(1_700_000_000_000)
	room := model.Room{Code: "ABC234", LiveKitRoom: "wp_playing", HostID: "p1", ControllerID: "p1", Sequence: 1, MediaEpoch: 1,
		Playback: model.PlaybackState{Speed: 1, Playing: true, UpdatedAt: now}, PlaybackIdleSince: now, CreatedAt: now, ExpiresAt: now + 600000}
	p := model.Participant{ID: "p1", RoomCode: room.Code, DeviceID: "device-123", Nickname: "Host", JoinedAt: now, LastSeenAt: now, Active: true}
	if err := s.CreateRoom(ctx, room, p); err != nil {
		t.Fatal(err)
	}
	stored, err := s.Room(ctx, room.Code)
	if err != nil || stored.PlaybackIdleSince != 0 {
		t.Fatalf("playing room idle timer = %d, err=%v", stored.PlaybackIdleSince, err)
	}
}

func TestRoomCodeConstraint(t *testing.T) {
	s := testStore(t)
	ctx := context.Background()
	now := time.Now().UnixMilli()
	room := model.Room{Code: "ABC234", LiveKitRoom: "wp_one", HostID: "p1", ControllerID: "p1", Sequence: 1, MediaEpoch: 1, Playback: model.PlaybackState{Speed: 1}, CreatedAt: now, ExpiresAt: now + 600000}
	p := model.Participant{ID: "p1", RoomCode: room.Code, DeviceID: "device-123", Nickname: "Host", JoinedAt: now, LastSeenAt: now, Active: true}
	if err := s.CreateRoom(ctx, room, p); err != nil {
		t.Fatal(err)
	}
	room.LiveKitRoom = "wp_two"
	p.ID = "p2"
	p.DeviceID = "device-456"
	if err := s.CreateRoom(ctx, room, p); !IsConstraint(err) {
		t.Fatalf("expected room code constraint, got %v", err)
	}
}

func TestSourceBundlePersistsAndClears(t *testing.T) {
	s := testStore(t)
	ctx := context.Background()
	now := time.Now().UnixMilli()
	room := model.Room{Code: "ABC234", LiveKitRoom: "wp_sources", HostID: "p1", ControllerID: "p1", Sequence: 1, MediaEpoch: 1,
		Playback: model.PlaybackState{Speed: 1}, SourceBundle: &model.SourceBundle{Version: 1, VodConfigURL: "https://source.example/vod.json"}, CreatedAt: now, ExpiresAt: now + 600000}
	p := model.Participant{ID: "p1", RoomCode: room.Code, DeviceID: "device-123", Nickname: "Host", JoinedAt: now, LastSeenAt: now, Active: true}
	if err := s.CreateRoom(ctx, room, p); err != nil {
		t.Fatal(err)
	}
	stored, err := s.Room(ctx, room.Code)
	if err != nil || stored.SourceBundle == nil || stored.SourceBundle.VodConfigURL != room.SourceBundle.VodConfigURL {
		t.Fatalf("source bundle not persisted: %#v, %v", stored.SourceBundle, err)
	}
	updated, err := s.SetSourceBundle(ctx, room.Code, nil)
	if err != nil || updated.SourceBundle != nil || updated.Sequence != 2 {
		t.Fatalf("source bundle not cleared: %#v, %v", updated, err)
	}
}

func TestControllerGrantIsSeededWhenStoreReopens(t *testing.T) {
	path := filepath.Join(t.TempDir(), "migration.db")
	ctx := context.Background()
	now := time.Now().UnixMilli()
	legacy, err := sql.Open("sqlite", path)
	if err != nil {
		t.Fatal(err)
	}
	_, err = legacy.Exec(`
		CREATE TABLE rooms (
			code TEXT PRIMARY KEY, livekit_room TEXT NOT NULL UNIQUE, host_id TEXT NOT NULL,
			controller_id TEXT NOT NULL, sequence INTEGER NOT NULL, media_epoch INTEGER NOT NULL,
			playback_json TEXT NOT NULL, created_at INTEGER NOT NULL, empty_since INTEGER NOT NULL DEFAULT 0,
			expires_at INTEGER NOT NULL, closed INTEGER NOT NULL DEFAULT 0
		);
		CREATE TABLE participants (
			id TEXT PRIMARY KEY, room_code TEXT NOT NULL REFERENCES rooms(code) ON DELETE CASCADE,
			device_id TEXT NOT NULL, nickname TEXT NOT NULL, joined_at INTEGER NOT NULL,
			last_seen_at INTEGER NOT NULL, active INTEGER NOT NULL, mic_blocked INTEGER NOT NULL DEFAULT 0,
			UNIQUE(room_code, device_id)
		);
		INSERT INTO rooms VALUES ('ABC234', 'wp_migration', 'p1', 'p2', 7, 1, '{"media":{},"positionMs":0,"durationMs":0,"playing":false,"speed":1,"updatedAt":0}', ?, 0, ?, 0);
		INSERT INTO participants VALUES ('p1', 'ABC234', 'device-123', 'Host', ?, ?, 1, 0);
		INSERT INTO participants VALUES ('p2', 'ABC234', 'device-456', 'Guest', ?, ?, 1, 0);
	`, now, now+600000, now, now, now+1, now)
	if err != nil {
		t.Fatal(err)
	}
	if err = legacy.Close(); err != nil {
		t.Fatal(err)
	}
	s, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = s.Close() })
	guest, err := s.Participant(ctx, "ABC234", "p2")
	if err != nil || !guest.CanControl {
		t.Fatalf("existing controller grant was not seeded: %#v %v", guest, err)
	}
	room, err := s.Room(ctx, "ABC234")
	if err != nil || room.PlaybackIdleSince < now {
		t.Fatalf("legacy paused room idle timer was not migrated: %#v %v", room, err)
	}
	if room.SourceBundle != nil {
		t.Fatalf("legacy room unexpectedly has source bundle: %#v", room.SourceBundle)
	}
}
